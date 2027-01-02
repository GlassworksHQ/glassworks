/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import dev.glassworks.testing.LoopbackNetwork
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ServerSocketFactory
import javax.net.SocketFactory

/**
 * Verifies parallel WebSocket TCP pre-connection on [HomeConnection]: opens TCP without sending any bytes before auth,
 * hands the socket off once via [HomeConnection.takePreconnected], and closes cleanly when discarded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [LoopbackNetwork::class])
class ParallelSocketPreconnectTest {
    private val app = RuntimeEnvironment.getApplication()
    private val savedRead = HomeNetwork.read
    private val net = ShadowNetwork.newInstance(9)
    private val lookup = Shadow.extract<LoopbackNetwork>(net)
    private val on = HomeNetwork(any = true, local = true, which = 1, active = net)

    /** Home Assistant's port, on this machine only. */
    private fun listening(): ServerSocket = ServerSocketFactory.getDefault().createServerSocket(0, 4, InetAddress.getLoopbackAddress())

    @Before
    fun setUp() {
        HomeNetwork.read = { on }
    }

    @After
    fun tearDown() {
        HomeNetwork.read = savedRead
    }

    @Test
    fun preconnectOpensSocketWithoutSendingBytesAndHandsOffOnce() {
        val accepted = CountDownLatch(1)
        val bytesBeforeAuth = AtomicInteger(0)
        val readTimedOut = CountDownLatch(1)
        listening().use { server ->
            val acceptThread = Thread {
                val peer = server.accept()
                accepted.countDown()
                peer.soTimeout = 200
                try {
                    val n = peer.getInputStream().read()
                    if (n >= 0) bytesBeforeAuth.incrementAndGet()
                } catch (_: SocketTimeoutException) {
                    readTimedOut.countDown()
                } finally {
                    runCatching { peer.close() }
                }
            }.apply { isDaemon = true; start() }

            val base = "http://homeassistant.local:${server.localPort}"
            val connection = HomeConnection(app, base, on)
            connection.startPreconnect()

            assertTrue("TCP preconnect accepted in background", accepted.await(5, TimeUnit.SECONDS))
            assertTrue("server saw zero bytes while waiting for auth", readTimedOut.await(2, TimeUnit.SECONDS))
            assertEquals(0, bytesBeforeAuth.get())
            assertEquals(1, lookup.boundSocketCount())

            val pre = connection.takePreconnected("homeassistant.local", server.localPort, secure = false, timeoutMs = 2_000)
            assertNotNull("claimed preconnected socket", pre)
            assertFalse(pre!!.plain.isClosed)
            assertNull("second take returns null (one-shot)", connection.takePreconnected("homeassistant.local", server.localPort, secure = false, timeoutMs = 100))
            pre.close()
            acceptThread.join(2_000)
        }
    }

    @Test
    fun closePreconnectedDropsUnusedSocketWithoutSendingBytes() {
        val accepted = CountDownLatch(1)
        val closedByClient = CountDownLatch(1)
        val bytesSeen = AtomicInteger(0)
        listening().use { server ->
            val acceptThread = Thread {
                val peer = server.accept()
                accepted.countDown()
                peer.soTimeout = 3_000
                try {
                    val b = peer.getInputStream().read()
                    if (b < 0) closedByClient.countDown() else bytesSeen.incrementAndGet()
                } finally {
                    runCatching { peer.close() }
                }
            }.apply { isDaemon = true; start() }

            val base = "http://homeassistant.local:${server.localPort}"
            val connection = HomeConnection(app, base, on)
            connection.startPreconnect()
            assertTrue("preconnect accepted", accepted.await(5, TimeUnit.SECONDS))

            // Give the preconnect task a moment to complete and store the socket, then discard it.
            Thread.sleep(100)
            connection.closePreconnected()
            assertTrue("server sees EOF after discard", closedByClient.await(3, TimeUnit.SECONDS))
            assertEquals("no bytes ever sent on discarded socket", 0, bytesSeen.get())
            assertNull(connection.takePreconnected("homeassistant.local", server.localPort, secure = false, timeoutMs = 100))
            acceptThread.join(2_000)
        }
    }

    /** A token can get lost on its way, and with it who would have taken the connection. */
    @Test
    fun oneThatNobodyTakesClosesByItself() {
        listening().use { server ->
            val connection = HomeConnection(app, "http://homeassistant.local:${server.localPort}", on)
            connection.startPreconnect(keepMs = 200)
            server.accept().use { peer ->
                peer.soTimeout = 5_000
                assertEquals("closed, and nothing was sent", -1, peer.getInputStream().read())
            }
            assertNull(connection.takePreconnected("homeassistant.local", server.localPort, secure = false, timeoutMs = 100))
        }
    }

    @Test
    fun oneStillOnItsWayClosesOnceItsThere() {
        val go = CountDownLatch(1)
        val made = SocketFactory.getDefault().createSocket()
        val socket = EarlySocket("homeassistant.local", 8123, secure = false, keepMs = 60_000) { go.await(); made }
        socket.start(1_000)
        assertNull("not waited for any longer", socket.take(50))
        go.countDown()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!made.isClosed && System.nanoTime() < until) Thread.sleep(10)
        assertTrue("it came after nobody waited", made.isClosed)
    }
}
