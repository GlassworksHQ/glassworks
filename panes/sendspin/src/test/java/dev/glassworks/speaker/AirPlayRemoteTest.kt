/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.glassworks.raop.DacpRemote
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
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
    /** The receiver's run that owns the remote. */
    private val run = Any()
    /** Carries commands out on the caller's thread, so a test sees each one's result at once. */
    private val now = Executor { it.run() }

    private fun remoteFor(find: (DacpRemote) -> AirPlayRemote.Found?, sends: Executor = now) =
        AirPlayRemote(find, { changes.incrementAndGet() }, sends).also { it.open(run) }

    private fun waitFor(cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { assertTrue("timed out", System.currentTimeMillis() < until); Thread.sleep(10) }
    }

    @Test fun buttonsOnceFoundAndCommandsReachTheSender() {
        val looked = CopyOnWriteArrayList<String>()
        val r = remoteFor({ looked += it.serviceName; AirPlayRemote.Found(server.localPort, loopback) })
        assertFalse(r.ready)
        assertFalse("nothing to send to", r.send(DacpRemote.Command.PAUSE))
        r.use(run, remote)
        waitFor { r.ready }
        assertEquals(listOf("iTunes_Ctrl_14D3D7A1E3D4B1E2"), looked.toList())
        assertTrue(r.send(DacpRemote.Command.PAUSE))
        assertTrue(r.send(DacpRemote.Command.NEXT))
        assertEquals(listOf("/ctrl-int/1/pause", "/ctrl-int/1/nextitem"), paths.toList())
        r.use(run, remote) // the same remote again: nothing changes
        assertTrue(r.ready)
        r.use(run, null) // the sender left
        assertFalse(r.ready)
        assertTrue(changes.get() >= 2)
    }

    @Test fun aSenderThatStopsAnsweringLosesItsButtons() {
        val r = remoteFor({ AirPlayRemote.Found(server.localPort, loopback) })
        r.use(run, remote)
        waitFor { r.ready }
        answer = 403
        assertTrue("queued", r.send(DacpRemote.Command.PLAY)) // carried out at once here: the sender refuses it
        assertFalse("the sheet goes back to saying where to pause", r.ready)
        assertFalse("nothing to send to", r.send(DacpRemote.Command.PLAY))
        assertEquals("only one try reached the sender", 1, paths.size)
    }

    @Test fun noAnnouncementMeansNoButtons() {
        val asked = CountDownLatch(1)
        val r = remoteFor({ asked.countDown(); null })
        r.use(run, remote)
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertFalse(r.ready)
        assertEquals(0, changes.get())
    }

    @Test fun aLateAnswerForTheLastSenderIsDropped() {
        val gate = CountDownLatch(1)
        val r = remoteFor({ gate.await(5, TimeUnit.SECONDS); AirPlayRemote.Found(server.localPort, loopback) })
        r.use(run, remote)
        r.use(run, null) // the sender left before its lookup came back
        gate.countDown()
        Thread.sleep(200)
        assertFalse(r.ready)
    }

    @Test fun aRemoteAnnouncedFromAnotherHostGetsNoToken() {
        // Someone else announces iTunes_Ctrl_<the sender's id>: its port isn't the sender's, and it gets nothing.
        val asked = CountDownLatch(1)
        val r = remoteFor({ asked.countDown(); AirPlayRemote.Found(server.localPort, InetAddress.getByName("192.0.2.66")) })
        r.use(run, remote)
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertFalse("no buttons", r.ready)
        assertFalse(r.send(DacpRemote.Command.PAUSE))
        assertEquals("nothing sent anywhere", emptyList<String>(), paths.toList())
        assertEquals(0, changes.get())
    }

    @Test fun anAddressOfTheOtherFamilyKeepsTheButtonsAndAsksTheSender() {
        // mDNS gave the sender's IPv6 address while it plays over IPv4 (or none): the port is used, on the sender's address.
        for (host in listOf(InetAddress.getByName("::1"), null)) {
            paths.clear()
            val r = remoteFor({ AirPlayRemote.Found(server.localPort, host) })
            r.use(run, remote)
            waitFor { r.ready }
            assertTrue(r.send(DacpRemote.Command.NEXT))
            assertEquals(listOf("/ctrl-int/1/nextitem"), paths.toList())
        }
    }

    @Test fun aStoppedRunCantBringItsSenderBack() {
        val looked = AtomicInteger()
        val r = remoteFor({ looked.incrementAndGet(); AirPlayRemote.Found(server.localPort, loopback) })
        r.close(run) // stop() ran first...
        r.use(run, remote) // ...then the stopped run's late callback
        Thread.sleep(200)
        assertFalse(r.ready)
        assertEquals("not even looked up", 0, looked.get())
        val next = Any()
        r.open(next) // a new run: the old one's callbacks still don't count
        r.use(run, remote)
        Thread.sleep(100)
        assertEquals(0, looked.get())
        r.use(next, remote)
        waitFor { r.ready }
        r.close(run) // the old run's stop, late: the new run keeps its remote
        assertTrue(r.ready)
        r.close(next)
        assertFalse(r.ready)
    }

    @Test fun aCommandForASenderThatLeftIsDropped() {
        val queued = LinkedBlockingQueue<Runnable>()
        val r = remoteFor({ AirPlayRemote.Found(server.localPort, loopback) }, Executor { queued.put(it) })
        r.use(run, remote)
        waitFor { r.ready }
        assertTrue("queued, not sent on the caller's thread", r.send(DacpRemote.Command.PAUSE))
        assertTrue(paths.isEmpty())
        // Another sender takes over before the queue gets to the command.
        val other = DacpRemote("0A0B0C0D", "3482910331", loopback)
        r.use(run, other)
        waitFor { r.ready }
        queued.take().run()
        assertEquals("the new sender didn't get the old one's Pause", emptyList<String>(), paths.toList())
        assertTrue(r.ready)
        assertTrue(r.send(DacpRemote.Command.PAUSE))
        queued.take().run()
        assertEquals(listOf("/ctrl-int/1/pause"), paths.toList())
    }

    @Test fun aSlowSenderDoesntHoldUpTheCaller() {
        val silent = ServerSocket(0, 1, loopback) // accepts, never answers
        try {
            val r = AirPlayRemote({ AirPlayRemote.Found(silent.localPort, loopback) }, { changes.incrementAndGet() }).also { it.open(run) }
            r.use(run, remote)
            waitFor { r.ready }
            val t = System.nanoTime()
            repeat(3) { assertTrue(r.send(DacpRemote.Command.NEXT)) }
            assertTrue("returned at once", System.nanoTime() - t < 500_000_000L)
            r.close(run) // the pane stops: nothing waits for the sender
            assertFalse(r.ready)
            assertFalse(r.send(DacpRemote.Command.NEXT))
        } finally { silent.close() }
    }

    /** An NsdManager stand-in: [services] are seen at once; [failures] refuse each resolve in turn, then it resolves. */
    private class FakeNsd(private val services: List<String>, private val failures: List<Int>, private val port: Int = 3689) : AirPlayRemote.Nsd {
        val resolves = AtomicInteger()
        var stopped = false
        override fun browse(type: String, found: (NsdServiceInfo) -> Unit, failed: () -> Unit): () -> Unit {
            assertEquals("_dacp._tcp", type)
            services.forEach { name -> found(NsdServiceInfo().apply { serviceName = name; serviceType = type }) }
            return { stopped = true }
        }
        override fun resolve(info: NsdServiceInfo, done: (NsdServiceInfo?, Int) -> Unit) {
            val code = failures.getOrNull(resolves.getAndIncrement()) // FAILURE_INTERNAL_ERROR is 0
            if (code != null) return done(null, code)
            done(NsdServiceInfo().apply { serviceName = info.serviceName; port = this@FakeNsd.port; host = InetAddress.getByName("192.0.2.10") }, 0)
        }
    }

    @Test fun theLookupTriesAgainWhileAnotherResolveIsActive() {
        // Android 10 resolves one service at a time: another app's (or the last sender's) resolve refuses ours.
        val busy = NsdManager.FAILURE_ALREADY_ACTIVE
        val nsd = FakeNsd(listOf("iTunes_Ctrl_FFFF", "itunes_ctrl_14d3d7a1e3d4b1e2"), listOf(busy, busy, NsdManager.FAILURE_INTERNAL_ERROR))
        val f = AirPlayRemote.lookup(nsd, remote, findMs = 5_000, retryMs = 10)
        assertEquals(AirPlayRemote.Found(3689, InetAddress.getByName("192.0.2.10")), f)
        assertEquals(4, nsd.resolves.get())
        assertTrue("browsing stopped", nsd.stopped)
    }

    @Test fun theLookupGivesUpInTime() {
        val nsd = FakeNsd(listOf("iTunes_Ctrl_14D3D7A1E3D4B1E2"), List(1_000) { NsdManager.FAILURE_ALREADY_ACTIVE })
        val t = System.nanoTime()
        assertNull(AirPlayRemote.lookup(nsd, remote, findMs = 300, retryMs = 10))
        assertTrue(System.nanoTime() - t < 2_000_000_000L)
        assertTrue(nsd.stopped)
        assertNull("another sender's remote only", AirPlayRemote.lookup(FakeNsd(listOf("iTunes_Ctrl_FFFF"), emptyList()), remote, findMs = 200))
    }

    @Test fun mdnsReturnsNullWithoutNsdService() {
        val base = org.robolectric.RuntimeEnvironment.getApplication()
        val ctx = object : android.content.ContextWrapper(base) {
            override fun getSystemService(name: String): Any? =
                if (name == android.content.Context.NSD_SERVICE) null else super.getSystemService(name)
        }
        assertNull(AirPlayRemote.mdns(ctx)(remote))
    }
}
