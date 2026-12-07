/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.DashboardConfigRead
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The answers the client holds until Home Assistant has said who the user is and which panels they have
 * ([dev.glassworks.engine.vitro.data.HaBootstrapMetadata]'s `releaseHeldForAccess`): the dashboard's config, here. One
 * that throws skipped the rest and `onAccessKnown`, which the warm start waits for: the page stayed on Loading.
 */
class HeldForAccessTest {
    @get:Rule val lockOrder = LockOrderChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private val clients = CopyOnWriteArrayList<HaDashboardClient>()

    private class Listener(private val throwOnConfig: Boolean) : HaDashboardClient.Listener {
        val configs = AtomicInteger()
        val failed = CopyOnWriteArrayList<String>()
        val accessKnown = AtomicInteger()
        override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) {
            configs.incrementAndGet()
            if (throwOnConfig) throw IllegalStateException("a listener that throws")
        }
        override fun onDashboardConfigFailed(urlPath: String?, code: String) { failed += code }
        override fun onAccessKnown() { accessKnown.incrementAndGet() }
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        server.shutdown()
        DashboardConfigRead.parse = LovelaceParser::parseDashboard
        VitroFailures.listener = null
    }

    /** A client whose dashboard config comes before the user (`auth/current_user` answers late), so it is held. */
    private fun start(listener: Listener) {
        server.answerDelayMs = { type -> if (type == "auth/current_user") 400L else 0L }
        val c = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = listener,
        )
        clients += c
        c.subscribeViewEntities(emptySet())
        c.start("wall-test")
    }

    @Test
    fun aHeldAnswerThatThrowsStillLetsAccessBeKnown() {
        val reported = CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, _, _ -> reported += where }
        val listener = Listener(throwOnConfig = true)
        start(listener)
        awaitCondition("the held config ran: ${server.describe()}") { listener.configs.get() == 1 }
        awaitCondition("onAccessKnown after it: $reported") { listener.accessKnown.get() == 1 }
        assertTrue("the throw is reported: $reported", reported.any { "held answer" in it })
    }

    /** A config Vitro can't read is a failed one, which HA's frontend shows: not a page left on Loading. */
    @Test
    fun aConfigThatCantBeReadIsAFailedConfig() {
        DashboardConfigRead.parse = { throw IllegalArgumentException("a config the parser can't read") }
        val listener = Listener(throwOnConfig = false)
        start(listener)
        awaitCondition("the config failed: ${server.describe()}") { listener.failed.isNotEmpty() }
        awaitCondition("onAccessKnown") { listener.accessKnown.get() == 1 }
        assertEquals(listOf(DashboardConfigRead.UNREADABLE), listener.failed.toList())
        assertEquals(0, listener.configs.get())
    }
}
