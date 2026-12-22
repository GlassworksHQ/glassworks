/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Island pop-up fragment links, `location-changed` fragment preservation, plain `<a href="#x">` pop-up routing, and
 * island address/capability leak prevention (#3506).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandPopUpLinksTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val start = "$base/wall-test/start"
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = start)

    private val lifecycle = Robolectric.buildActivity(Activity::class.java)
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()
    private val islandServers = ArrayList<VitroIslandServer>()

    @Before fun setUp() {
        activity = lifecycle.setup().get()
        server.resources = JSONArray()
            .put(JSONObject().put("url", "/hacsfiles/Bubble-Card/bubble-card.js").put("type", "module"))
            .put(JSONObject().put("url", "/local/acme-island-card.js").put("type", "module"))
        server.dashboards = JSONArray().put(JSONObject().put("url_path", "wall-test").put("title", "Wall"))
        server.dashboardConfig = JSONObject(WALL_WITH_ISLAND_AND_POPUP)
    }

    @After fun tearDown() {
        islandServers.forEach { runCatching { it.stop() } }
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun engine(fb: RecordingEngine) = VitroEngine(
        fallback = fb, settings = { settings }, enabled = { true },
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
    ).also { engines += it }

    private fun openPage(e: VitroEngine): Page = e.open(activity, host, Color.BLACK).also {
        opened += it
        it.view.layout(0, 0, 1024, 600)
    }

    private fun vitroView(p: Page): VitroView {
        val g = p.view as ViewGroup
        return (0 until g.childCount).map { g.getChildAt(it) }.filterIsInstance<VitroView>().single()
    }

    private fun findIsland(root: View): WebIslandCardView? {
        if (root is WebIslandCardView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findIsland(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun openLoaded(): Triple<RecordingEngine, Page, WebIslandCardView> {
        val fb = RecordingEngine()
        val p = openPage(engine(fb))
        p.load(start)
        awaitMain("native view with island built") { findIsland(vitroView(p)) != null }
        val island = findIsland(vitroView(p))!!
        return Triple(fb, p, island)
    }

    @Test
    fun bareFragmentNavigateFromIslandOpensPopUpOnCurrentView() {
        val (fb, p, island) = openLoaded()
        val noReply: (JSONObject) -> Unit = { throw AssertionError("navigate needs no reply") }

        // Bare #lights from an island (hass-action navigate, location-changed, or plain <a href="#lights">) resolves
        // against the current page URL (/wall-test/start) and hands off to HA's frontend for the matching pop-up.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "#lights"), noReply)
        awaitMain("pop-up hands off to HA frontend") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.pages[fb.opens.indexOf(fb.opens.single { it.background == Color.BLACK })]
        assertEquals(listOf("$start#lights"), fp.loads.toList())

        // Back closes the pop-up and returns to the native view without losing the route.
        p.goBack()
        idle()
        assertEquals(start, host.locations.last())
    }

    @Test
    fun unmatchedBareFragmentFromIslandStaysNative() {
        val (fb, _, island) = openLoaded()
        val noReply: (JSONObject) -> Unit = { throw AssertionError("navigate needs no reply") }

        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "#not-a-popup"), noReply)
        idle()
        assertFalse("unmatched fragment must stay native", fb.opens.any { it.background == Color.BLACK })
        assertEquals("$start#not-a-popup", host.locations.last())
    }

    @Test
    fun islandAddressAndCapabilityNeverLeaveBridge() {
        val isrv = VitroIslandServer(haBase = { base }, accessToken = { FakeHaServer.TOKEN }).also { islandServers += it }
        val origin = isrv.ensureStarted()
        val capPath = isrv.capPath
        val capHex = capPath.removePrefix("/")
        val capUpper = capHex.uppercase()
        val capEncoded = "%${capHex.substring(0, 2).uppercase()}${capHex.substring(2)}"
        val encodedHex = "%${capHex[0].code.toString(16)}${capHex.substring(1)}"
        val navigated = ArrayList<String>()
        val ctx = VitroCardContext(
            context = activity,
            haBase = base,
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = { navigated += it },
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
            islandServer = isrv,
            pageUrl = { start },
        )
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:acme-island-card"}""")))
        val noReply: (JSONObject) -> Unit = { throw AssertionError("no reply expected") }

        val leakyPaths = listOf(
            "$capPath/__vitro/island/s1",
            "/__vitro/island/s1",
            "/lovelace/1#$capHex",
            "/lovelace/1#$capUpper",
            "/lovelace/1#$encodedHex",
            "/lovelace/1?cap=$capHex",
            "/lovelace/1?cap=$capEncoded",
            "/lovelace/1?ref=$origin/lovelace/1",
            "#/$capHex/__vitro/island/s1",
            "#/__vitro/island/s1",
            "/lovelace/1?x=%2F__vitro%2Fws%2Fs1",
            "$origin/lovelace/1",
            "https://evil.example/?leak=$origin$capPath/__vitro/island/s1",
            "https://evil.example/#$capHex",
        )
        for (bad in leakyPaths) {
            island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", bad), noReply)
            island.handleIslandMessage(
                JSONObject().put("type", "action").put("action", JSONObject().put("action", "navigate").put("navigation_path", bad)),
                noReply,
            )
            island.handleIslandMessage(
                JSONObject().put("type", "action").put("action", JSONObject().put("action", "url").put("url_path", bad)),
                noReply,
            )
        }
        idle()
        assertEquals("island address/capability must never leave via navigate or action", emptyList<String>(), navigated)

        // Legitimate paths (including a bare fragment resolved against start and a path with leading capPath stripped) still pass.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "#lights"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$capPath/lovelace/1"), noReply)
        // An action payload never strips capPath, so a leading capPath in action.navigation_path is also rejected.
        island.handleIslandMessage(
            JSONObject().put("type", "action").put("action", JSONObject().put("action", "navigate").put("navigation_path", "$capPath/lovelace/1")),
            noReply,
        )
        idle()
        assertEquals(listOf("/wall-test/start#lights", "/lovelace/1"), navigated)
    }

    @Test
    fun islandHtmlBakesViewPopUpHashesForPlainAnchorLinks() {
        val (_, _, island) = openLoaded()
        val f = WebIslandCardView::class.java.getDeclaredField("slotId").apply { isAccessible = true }
        val slotId = f.get(island) as String?
        val html = WebIslandCardView.buildIslandHtml(
            island.javaClass.superclass!!.superclass!!.getDeclaredField("ctx").apply { isAccessible = true }.get(island) as VitroCardContext,
            island.config,
            slotId = slotId ?: "s0",
        )
        assertTrue("island HTML bakes view pop-up hashes", html.contains("VITRO_POPUP_HASHES"))
        assertTrue("island HTML lists #lights from the view", html.contains("\"#lights\""))
        assertFalse("non-existent hash is not listed", html.contains("\"#toc-section\""))
    }

    private companion object {
        const val WALL_WITH_ISLAND_AND_POPUP = """{
            "title": "Wall",
            "views": [{
                "title": "Start",
                "path": "start",
                "cards": [
                    {"type": "custom:acme-island-card"},
                    {
                        "type": "vertical-stack",
                        "cards": [
                            {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#lights"},
                            {"type": "entities", "entities": ["light.kitchen"]}
                        ]
                    }
                ]
            }]
        }"""
    }
}
