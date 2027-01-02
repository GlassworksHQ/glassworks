/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Pocket connects ahead of its token only for a connection that's opened with it ([HaToken.toConnect]). */
class EarlyConnectionAskTest {
    @Test fun onlyTheConnectLoopsAskIsToConnect() {
        val server = FakeHaServer()
        val asks = CopyOnWriteArrayList<Boolean>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> asks += HaToken.connects; done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(), connect = server::connect, listener = object : HaDashboardClient.Listener {},
        )
        try {
            client.start("wall-test")
            awaitCondition("connected") { server.answered.contains("lovelace/config") }
            client.refreshToken(force = false) {} // the keep-alive's, a page change's and an island's
            assertEquals(listOf(true, false), asks.toList())
            server.dropConnection()
            awaitCondition("connected again") { asks.size == 3 }
            assertEquals(listOf(true, false, true), asks.toList())
        } finally {
            client.close()
            server.shutdown()
        }
    }
}
