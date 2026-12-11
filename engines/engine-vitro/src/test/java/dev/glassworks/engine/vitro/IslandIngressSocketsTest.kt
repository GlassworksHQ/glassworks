/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #1923, part 3: HA's ingress is served from an origin of its own ([VitroIslandServer.ingressOrigin]), and a WebSocket
 * doesn't follow the island origin's redirect there. The island page holds the ingress origin, and its script
 * (island-ingress.js, tested under node in tools/vitro-parity/test/island-ingress-sockets.test.mjs) opens a card's
 * ingress socket there: it runs before the card's own scripts, which may keep the page's WebSocket when they load
 * (engine.io-client does).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandIngressSocketsTest {
    private val server = VitroIslandServer(session = { "http://homeassistant.local:8123" to "made-up-token" })

    @After
    fun stop() = server.stop()

    private fun ctx(islands: VitroIslandServer?) = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), false),
        resources = listOf(LovelaceResource("/hacsfiles/scrypted-camera-card/card.js", "module")),
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        islandServer = islands,
    )

    private val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:scrypted-camera-card", "camera": "Doorbell"}"""))

    @Test
    fun theIslandPageOpensIngressSocketsOnTheIngressOriginBeforeTheCardLoads() {
        server.ensureStarted()
        val html = WebIslandCardView.buildIslandHtml(ctx(server), card, base = server.capPath)
        val ingress = server.ingressOrigin
        assertNotNull("building the page starts the ingress origin", ingress)
        val call = html.indexOf("vitroIngressSockets(window, \"$ingress\", \"${server.capPath}\");")
        assertTrue("the page names the ingress origin and its capability", call > 0)
        assertTrue("in a script before the card's", call < html.indexOf("/hacsfiles/scrypted-camera-card/card.js"))
        assertTrue(html.contains("function vitroIngressSockets("))
    }

    @Test
    fun withoutAnIslandServerThePageHasNoIngressScript() {
        val html = WebIslandCardView.buildIslandHtml(ctx(null), card)
        assertFalse(html.contains("vitroIngressSockets"))
    }
}
