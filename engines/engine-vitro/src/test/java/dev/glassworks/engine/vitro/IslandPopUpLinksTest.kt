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
import android.widget.FrameLayout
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
    fun islandAddressAndCapabilityNeverLeaveBridgeAndLegitimateIslandOriginPathsWork() {
        val isrv = VitroIslandServer(haBase = { base }, accessToken = { FakeHaServer.TOKEN }).also { islandServers += it }
        val origin = isrv.ensureStarted()
        val capPath = isrv.capPath
        val capHex = capPath.removePrefix("/")
        val capUpper = capHex.uppercase()
        // L6: real single- and double-percent-encoding of a middle character (neither contains raw capHex).
        val midHex = capHex[4].code.toString(16).uppercase().padStart(2, '0')
        val capEncoded = "${capHex.substring(0, 4)}%$midHex${capHex.substring(5)}"
        val capDoubleEncoded = "${capHex.substring(0, 4)}%25$midHex${capHex.substring(5)}"
        assertFalse("single-encoded token must not contain raw token", capEncoded.contains(capHex, ignoreCase = true))
        assertFalse("double-encoded token must not contain raw token", capDoubleEncoded.contains(capHex, ignoreCase = true))
        val navigated = ArrayList<String>()
        var currentPage = start
        val ctx = VitroCardContext(
            context = activity,
            haBase = base,
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = { path ->
                navigated += path
                if (path.startsWith("/")) currentPage = "$base$path"
            },
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
            islandServer = isrv,
            pageUrl = { currentPage },
        )
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:acme-island-card"}""")))
        val noReply: (JSONObject) -> Unit = { throw AssertionError("no reply expected") }

        val leakyPaths = listOf(
            "$capPath/__vitro/island/s1",
            "/__vitro/island/s1",
            "$origin/__vitro/island/s1",
            "$origin$capPath/__vitro/island/s1",
            "/lovelace/1#$capHex",
            "/lovelace/1#$capUpper",
            "/lovelace/1#$capEncoded",
            "/lovelace/1#$capDoubleEncoded",
            "/lovelace/1?cap=$capHex",
            "/lovelace/1?cap=$capEncoded",
            "/lovelace/1?ref=$origin/lovelace/1",
            "#/$capHex/__vitro/island/s1",
            "#/__vitro/island/s1",
            "/lovelace/1?x=%2F__vitro%2Fws%2Fs1",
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

        // L1: `/wall-test/other` followed immediately on the socket thread by `#lights` resolves `#lights` on the main
        // thread AFTER `/wall-test/other` updates `currentPage`, never against the stale `start` view.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "/wall-test/other"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "#lights"), noReply)
        // L3: absolute URLs on the island's own origin (e.g. from `hass.hassUrl('/local/x.pdf')`) rewrite to HA paths.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$origin/local/x.pdf"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$origin$capPath/local/y.pdf"), noReply)
        island.handleIslandMessage(
            JSONObject().put("type", "action").put("action", JSONObject().put("action", "url").put("url_path", "$origin/local/z.pdf")),
            noReply,
        )
        // L4: capability-prefixed path works consistently with and without `confirmation`.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$capPath/lovelace/1"), noReply)
        island.handleIslandMessage(
            JSONObject().put("type", "action").put("action", JSONObject().put("action", "navigate").put("navigation_path", "$capPath/lovelace/2")),
            noReply,
        )
        // Finding 3: island's own page path + `#lights` or `?edit=1` (e.g. `location.pathname + '#lights'` or
        // `location.href.split('#')[0] + '#lights'`) rewrites to its query/hash and resolves against the current view.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$capPath/__vitro/island/s1#lights"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$capPath/__vitro/island/s1?edit=1"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$origin$capPath/__vitro/island/s1#lights"), noReply)
        island.handleIslandMessage(
            JSONObject().put("type", "action").put("action", JSONObject().put("action", "navigate").put("navigation_path", "$capPath/__vitro/island/s1#lights")),
            noReply,
        )
        // Capability in the hash of the island's own page path still drops.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "$capPath/__vitro/island/s1#$capHex"), noReply)
        idle()
        assertEquals(
            listOf(
                "/wall-test/other",
                "/wall-test/other#lights",
                "/local/x.pdf",
                "/local/y.pdf",
                "/local/z.pdf",
                "/lovelace/1",
                "/lovelace/2",
                "/lovelace/2#lights",
                "/lovelace/2?edit=1",
                "/lovelace/2?edit=1#lights",
                "/lovelace/2?edit=1#lights",
            ),
            navigated,
        )
    }

    @Test
    fun allowsLoadMapsIslandAndIngressPathsAndDropsAccidentalLeaks() {
        val (fb, _, _) = openLoaded()
        val eng = engines.single()
        val isrv = eng.islandServer
        val origin = isrv.ensureStarted()
        val capPath = isrv.capPath
        val capHex = capPath.removePrefix("/")
        val capEncoded = capHex.substring(0, 4) + "%%%02X".format(capHex[4].code) + capHex.substring(5)
        // Start the ingress server so ingressOrigin is active.
        val ingressField = VitroIslandServer::class.java.getDeclaredField("ingress").apply { isAccessible = true }
        val ingress = ingressField.get(isrv)
        val ingressOrigin = ingress.javaClass.getDeclaredMethod("ensureStarted").invoke(ingress) as String

        val islandOpen = fb.opens.first { it.background == Color.TRANSPARENT }
        val islandHost = islandOpen.host
        val islandUrl = fb.pages[fb.opens.indexOf(islandOpen)].loads.first()

        // Island's own page and about:blank load inside the island.
        assertTrue(islandHost.allowsLoad("about:blank"))
        assertTrue(islandHost.allowsLoad(islandUrl))

        val before = host.locations.size
        // Leaky URLs must be dropped without navigating, including ingress non-ingress paths and ingress URLs carrying the capability.
        for (bad in listOf(
            "$origin$capPath/__vitro/ws/s1",
            "$origin/__vitro/island/s9",
            "$origin/lovelace/1#$capHex",
            "https://evil.example/?leak=$origin/x",
            "https://evil.example/#$capHex",
            "$ingressOrigin/not-ingress",
            "$ingressOrigin/api/hassio_ingress/sess1/page?cap=$capHex",
            "$ingressOrigin/api/hassio_ingress/sess1/page?cap=$capEncoded",
        )) {
            assertFalse("allowsLoad must never load $bad inside the island", islandHost.allowsLoad(bad))
        }
        idle()
        assertEquals("leaky allowsLoad URLs must not navigate", before, host.locations.size)

        // Finding 1: add-on ingress target=_blank link opens UNCHANGED on ingressOrigin so the 127.0.0.1 ingress_session cookie still applies.
        val ingressPage = "$ingressOrigin/api/hassio_ingress/sess1/page"
        assertFalse(islandHost.allowsLoad(ingressPage))
        awaitMain("ingress target=_blank navigated unchanged") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.pages[fb.opens.indexOf(fb.opens.single { it.background == Color.BLACK })]
        assertEquals("ingress link must keep ingressOrigin (not HA origin)", ingressPage, fp.loads.last())

        // Card-initiated ingress link via navigate/action also keeps ingressOrigin, while non-ingress or leaky ingress stays dropped.
        assertEquals(ingressPage, islandNavigateTarget(ingressPage, start, isrv))
        assertEquals(null, islandNavigateTarget("$ingressOrigin/api/hassio_ingress/sess1/page?cap=$capHex", start, isrv))
        assertEquals(null, islandNavigateTarget("$ingressOrigin/not-ingress", start, isrv))

        // Island-origin proxied HA document strips island origin and capPath cleanly.
        assertFalse(islandHost.allowsLoad("$origin$capPath/local/help.pdf"))
        awaitMain("proxied HA document navigated cleanly") { fp.loads.lastOrNull() == "$base/local/help.pdf" }

        // Ordinary external URL navigates in place.
        assertFalse(islandHost.allowsLoad("https://example.com/docs"))
        awaitMain("external URL navigated cleanly") { fp.loads.lastOrNull() == "https://example.com/docs" }
    }

    @Test
    fun adoptedIslandSendsUpdatedPopUpHashesBeforeSnapshot() {
        val isrv = VitroIslandServer(haBase = { base }, accessToken = { FakeHaServer.TOKEN }).also { islandServers += it }
        isrv.ensureStarted()
        val card = LovelaceParser.parseCard(JSONObject("""{"type":"custom:acme-island-card"}"""))
        val fakePage = RecordingPage(activity)
        fun makeCtx(hashes: Set<String>): VitroCardContext {
            val baseCtx = VitroCardContext(
                context = activity,
                haBase = base,
                store = EntityStore(),
                theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                subscribeTemplate = { _, _ -> {} },
                islandServer = isrv,
                openIslandPage = { fakePage },
            )
            return VitroCardContext(baseCtx.session, baseCtx.scope.copy(popUpHashes = hashes))
        }

        val root = FrameLayout(activity)
        activity.setContentView(root)
        val first = WebIslandCardView(makeCtx(setOf("#old")), card)
        root.addView(first)
        idle()
        val handed = first.handOff()
        assertTrue("first island handed off cleanly", handed != null)
        root.removeAllViews()

        val second = WebIslandCardView(makeCtx(setOf("#lights", "#kitchen")), card, adopted = handed)
        root.addView(second)
        idle()

        val slotField = WebIslandCardView::class.java.getDeclaredField("slotId").apply { isAccessible = true }
        val slotId = slotField.get(second) as String
        val slotsField = VitroIslandServer::class.java.getDeclaredField("slots").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val slots = slotsField.get(isrv) as Map<String, VitroIslandServer.SlotHandler>
        val handler = slots[slotId]!!

        val sent = ArrayList<JSONObject>()
        handler.onConnected { sent += it }
        val popUpIdx = sent.indexOfFirst { it.optString("type") == "popUpHashes" }
        val snapIdx = sent.indexOfFirst { it.optString("type") == "snapshot" }
        assertTrue("adopted island sends popUpHashes on connect", popUpIdx >= 0)
        assertTrue("popUpHashes arrives before snapshot", popUpIdx < snapIdx)
        val hashes = sent[popUpIdx].getJSONArray("hashes")
        assertEquals(listOf("#kitchen", "#lights"), (0 until hashes.length()).map { hashes.getString(it) })
        second.release()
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
        val match = requireNotNull(Regex("""const VITRO_POPUP_HASHES = new Set\(JSON\.parse\((".*")\)\);""").find(html)) {
            "island HTML must bake view pop-up hashes via JSON.parse"
        }
        val innerJson = org.json.JSONTokener(match.groupValues[1]).nextValue() as String
        val parsed = org.json.JSONArray(innerJson)
        val hashes = (0 until parsed.length()).map { parsed.getString(it) }
        assertTrue("island HTML lists #lights from the view", "#lights" in hashes)
        assertFalse("non-existent hash is not listed", "#toc-section" in hashes)
    }

    @Test
    fun islandHtmlSafelyEncodesQuotesBackslashesAndScriptEndInPopUpHashes() {
        val weird = """#a"b\c</script>"""
        val session = dev.glassworks.engine.vitro.ui.VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = dev.glassworks.engine.vitro.data.EntityStore(),
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        val ctx = VitroCardContext(
            session,
            dev.glassworks.engine.vitro.ui.CardScope(
                activity,
                dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), dark = true),
                dev.glassworks.engine.vitro.ui.ViewBuildTag(),
                popUpHashes = setOf(weird),
            ),
        )
        val card = dev.glassworks.engine.vitro.model.CardConfig(
            "custom:acme-island-card",
            raw = JSONObject("""{"type":"custom:acme-island-card"}"""),
        )
        val html = WebIslandCardView.buildIslandHtml(ctx, card, slotId = "s0")
        val moduleStart = html.indexOf("<script type=\"module\">")
        val moduleEnd = html.indexOf("</script>", moduleStart)
        val moduleBody = html.substring(moduleStart + "<script type=\"module\">".length, moduleEnd)
        val match = requireNotNull(Regex("""const VITRO_POPUP_HASHES = new Set\(JSON\.parse\((".*")\)\);""").find(moduleBody)) {
            "VITRO_POPUP_HASHES must stay inside the module script element"
        }
        assertFalse("raw </script> must never break out of the script element", "</script" in match.groupValues[1].lowercase())
        val innerJson = org.json.JSONTokener(match.groupValues[1]).nextValue() as String
        val parsed = org.json.JSONArray(innerJson)
        assertEquals(listOf(weird), (0 until parsed.length()).map { parsed.getString(it) })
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
                            {"type": "custom:bubble-card", "card_type": "pop-up", "popup_mode": "centered", "hash": "#lights"},
                            {"type": "entities", "entities": ["light.kitchen"]}
                        ]
                    }
                ]
            }]
        }"""
    }
}
