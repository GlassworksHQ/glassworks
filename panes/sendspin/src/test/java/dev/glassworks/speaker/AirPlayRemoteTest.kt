package dev.glassworks.speaker

import dev.glassworks.raop.DacpRemote
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The halo's AirPlay buttons: none until the sender's remote control is found, gone when it stops answering or the
 * sender leaves. A fake remote on loopback answers as iOS does (204 to the session's Active-Remote).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AirPlayRemoteTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val paths = CopyOnWriteArrayList<String>()
    @Volatile private var answer = 204
    private val server = ServerSocket(0, 50, loopback).also { s ->
        Thread {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { return@Thread }
                c.use {
                    val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val line = r.readLine() ?: return@use
                    var token: String? = null
                    while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break; if (h.startsWith("Active-Remote:", true)) token = h.substringAfter(':').trim() }
                    paths += line.split(' ')[1]
                    val code = if (token == "3482910331") answer else 403
                    it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
        }.apply { isDaemon = true; start() }
    }
    @After fun stop() = server.close()

    private val remote = DacpRemote("14D3D7A1E3D4B1E2", "3482910331", loopback)
    private val changes = AtomicInteger()

    private fun waitFor(cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { assertTrue("timed out", System.currentTimeMillis() < until); Thread.sleep(10) }
    }

    @Test fun buttonsOnceFoundAndCommandsReachTheSender() {
        val looked = CopyOnWriteArrayList<String>()
        val r = AirPlayRemote({ looked += it.serviceName; AirPlayRemote.Found(server.localPort, loopback) }, { changes.incrementAndGet() })
        assertFalse(r.ready)
        assertFalse("nothing to send to", r.send(DacpRemote.Command.PAUSE))
        r.use(remote)
        waitFor { r.ready }
        assertEquals(listOf("iTunes_Ctrl_14D3D7A1E3D4B1E2"), looked.toList())
        assertTrue(r.send(DacpRemote.Command.PAUSE))
        assertTrue(r.send(DacpRemote.Command.NEXT))
        assertEquals(listOf("/ctrl-int/1/pause", "/ctrl-int/1/nextitem"), paths.toList())
        r.use(remote) // the same remote again: nothing changes
        assertTrue(r.ready)
        r.use(null) // the sender left
        assertFalse(r.ready)
        assertTrue(changes.get() >= 2)
    }

    @Test fun aSenderThatStopsAnsweringLosesItsButtons() {
        val r = AirPlayRemote({ AirPlayRemote.Found(server.localPort, loopback) }, { changes.incrementAndGet() })
        r.use(remote)
        waitFor { r.ready }
        answer = 403
        assertFalse(r.send(DacpRemote.Command.PLAY))
        assertFalse("the sheet goes back to saying where to pause", r.ready)
        assertFalse(r.send(DacpRemote.Command.PLAY))
        assertEquals("only one try reached the sender", 1, paths.size)
    }

    @Test fun noAnnouncementMeansNoButtons() {
        val asked = CountDownLatch(1)
        val r = AirPlayRemote({ asked.countDown(); null }, { changes.incrementAndGet() })
        r.use(remote)
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertFalse(r.ready)
        assertEquals(0, changes.get())
    }

    @Test fun aLateAnswerForTheLastSenderIsDropped() {
        val gate = CountDownLatch(1)
        val r = AirPlayRemote({ gate.await(5, TimeUnit.SECONDS); AirPlayRemote.Found(server.localPort, loopback) }, { changes.incrementAndGet() })
        r.use(remote)
        r.use(null) // the sender left before its lookup came back
        gate.countDown()
        Thread.sleep(200)
        assertFalse(r.ready)
    }
}
