/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [FakeHaServer.shutdown] refuses new connections first and gives a closing client whose connection is just opening
 * a short grace period to close its socket (#4897), while still failing when a client was never closed (#4387).
 */
class FakeHaServerShutdownTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val listener = object : HaDashboardClient.Listener {}

    @Test
    fun shutdownWaitsForAClosingClientWhoseConnectionIsJustOpening() {
        val server = FakeHaServer()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        // greeting() runs inside FakeHaServer.connect() after adding the socket and before connect() returns.
        server.greeting = {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            JSONObject().put("type", "auth_required").put("ha_version", server.haVersion)
        }
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = listener,
        )
        client.start("wall-test")
        val releaser = Thread({
            Thread.sleep(80)
            release.countDown()
        }, "test-release-connect").apply { isDaemon = true }
        try {
            assertTrue("connect reached greeting", entered.await(10, TimeUnit.SECONDS))
            // Close the client while HaWsTransport.loop() is still inside connect(), before `socket = ws`.
            client.close()
            releaser.start()
            server.shutdown()
            assertTrue("the closing client closed the socket", server.sockets.single().closed)
        } finally {
            release.countDown()
            releaser.join(5_000)
            client.close()
        }
    }

    @Test
    fun shutdownStillFailsForAClientThatWasNeverClosed() {
        val server = FakeHaServer()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = listener,
        )
        client.start("wall-test")
        try {
            awaitCondition("client opened a socket") { server.sockets.isNotEmpty() }
            val err = assertThrows(AssertionError::class.java) { server.shutdown() }
            assertTrue(err.message.orEmpty(), "connection(s) [1] still open as the test ends" in err.message.orEmpty())
        } finally {
            client.close()
        }
    }
}
