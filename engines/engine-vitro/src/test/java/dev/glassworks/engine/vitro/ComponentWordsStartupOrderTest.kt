/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaBootstrapMetadata
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * #1824: a language change that lands between a new connection's `auth_ok` and its startup (a previous connection's
 * frontend strings, read on their own thread, whose install changed the language) asks for every component's words
 * only after the connection follows `component_loaded`. HA handles a connection's messages in order: a component it
 * loads after the subscription has an event, and one before it is in the words' answer, so asked before it, a
 * component HA loads in between has neither.
 */
class ComponentWordsStartupOrderTest {
    @get:Rule val lockOrder = LockOrderChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private val clients = ArrayList<HaDashboardClient>()

    @Before fun setUp() = HaDisplay.reset()

    @After fun tearDown() {
        clients.forEach { it.close() }
        server.shutdown()
        HaLocale.reset()
        HaDisplay.reset()
    }

    private fun HaDashboardClient.metadata(): HaBootstrapMetadata =
        HaDashboardClient::class.java.getDeclaredField("metadata").apply { isAccessible = true }.get(this) as HaBootstrapMetadata

    private fun everyComponentsWords(o: JSONObject) =
        o.optString("type") == "frontend/get_translations" && o.optString("category") == "entity_component" && !o.has("integration")

    private fun followsComponents(o: JSONObject) = o.optString("type") == "subscribe_events" && o.optString("event_type") == "component_loaded"

    @Test
    fun aLanguageChangeBeforeTheStartupAsksForEveryComponentsWordsOnlyAfterTheSubscription() {
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(), connect = server::connect, listener = object : HaDashboardClient.Listener {},
        ).also { clients += it }
        client.start(null)
        awaitCondition("the first connection's startup") { server.sockets.size == 1 && server.sockets[0].received.any(::followsComponents) }

        // In the next connection's window (auth_ok in, its startup not yet run): the language changes, as a previous
        // connection's strings do when their install moves it.
        val metadata = client.metadata()
        metadata.onStartupForTests = { metadata.onStartupForTests = null; metadata.languageChanged() }
        server.dropConnection()
        awaitCondition("the second connection follows components") { server.sockets.size == 2 && server.sockets[1].received.any(::followsComponents) }
        awaitCondition("its words asked for") { server.sockets[1].received.any(::everyComponentsWords) }

        val wire = server.sockets[1].received.toList()
        val followed = wire.indexOfFirst(::followsComponents)
        val asked = wire.indexOfFirst(::everyComponentsWords)
        assertTrue(
            "every component's words asked for at $asked, before component_loaded is followed at $followed: " +
                wire.map { it.optString("type") + (it.optString("event_type").takeIf { e -> e.isNotEmpty() }?.let { e -> " $e" } ?: "") },
            asked > followed,
        )
    }
}
