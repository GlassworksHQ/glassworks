/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandPage
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.BubbleModules
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaResources
import dev.glassworks.engine.vitro.data.HaStartPage
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.HaWsTransport
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Custom card modules registered via HA's `add_extra_js_url` / `frontend: extra_module_url` (#4793):
 * emitted on HA's start page `/` (not in `lovelace/resources`) across supported HA frontend templates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtraModulesTest {
    @get:Rule val lockOrder = LockOrderChecks()

    private lateinit var frontendCache: File
    private lateinit var warmCacheDir: File
    private val clients = CopyOnWriteArrayList<HaDashboardClient>()
    private val servers = CopyOnWriteArrayList<FakeHaServer>()

    @Before
    fun setUp() {
        frontendCache = Files.createTempDirectory("vitro-extra-modules-frontend").toFile()
        warmCacheDir = Files.createTempDirectory("vitro-extra-modules-warm").toFile()
        HaFrontend.cacheDir = frontendCache
        HaFrontend.reset()
        HaText.reset()
        HaDisplay.reset()
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        clients.clear()
        servers.forEach { it.shutdown() }
        servers.clear()
        HaFrontend.awaitIdle()
        HaFrontend.reset()
        HaFrontend.cacheDir = null
        HaText.reset()
        HaDisplay.reset()
        frontendCache.deleteRecursively()
        warmCacheDir.deleteRecursively()
    }

    @Test
    fun extraModulesFromSupportedHaStartPagesReachResourcesWhenLovelaceResourcesIsEmpty() {
        val mod = "/acme_integration/acme-card.js?v=1"
        val es5 = "/acme_integration/acme-card-es5.js"
        for ((version, page) in listOf(
            "20260930.5" to startPage20260930(listOf(mod), listOf(es5)),
            "20261028.8" to startPage20261028(listOf(mod), listOf(es5)),
            "20261125.5" to startPage20261125(listOf(mod), listOf(es5)),
        )) {
            HaFrontend.reset()
            HaText.reset()
            HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") page.toByteArray() else null }
            val server = FakeHaServer().also { servers += it }
            server.resources = JSONArray()
            val delivered = CopyOnWriteArrayList<List<LovelaceResource>>()
            val client = HaDashboardClient(
                haBase = FakeHaServer.BASE,
                tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
                store = EntityStore(),
                connect = server::connect,
                listener = object : HaDashboardClient.Listener {
                    override fun onResources(resources: List<LovelaceResource>) {
                        delivered += resources
                    }
                },
            ).also { clients += it }
            client.start(null)
            awaitCondition("$version lovelace/resources answered") { delivered.isNotEmpty() }
            assertTrue("$version start page read", HaFrontend.awaitIdle())
            assertEquals(
                "$version: extra module from start page must reach resources (ES5 variant excluded)",
                listOf(LovelaceResource(mod, "module")),
                delivered.last(),
            )
            client.close()
            server.shutdown()
        }

        // ES5-only start page yields no modern extra modules (HA guards `_ls` behind `if (!window.latestJS)`).
        assertEquals(
            emptyList<String>(),
            HaStartPage.extraModules(startPage20261125(emptyList(), listOf(es5)), FakeHaServer.BASE),
        )
    }

    @Test
    fun loadingOrderMatchesHaAndDeduplicatesNormalizedUrlsWhilePreservingDistinctQueries() {
        val origin = FakeHaServer.BASE
        val extra = listOf(
            "/extra/first.js",
            "/local/shared.js?v=1",
            "$origin/local/abs.js",
            "/local/shared.js?v=1", // duplicate within start page
        )
        val lovelace = listOf(
            LovelaceResource("/local/shared.js?v=1", "module"), // exact duplicate of extra -> skip
            LovelaceResource("/local/abs.js", "module"), // resolves to same normalized URL as $origin/local/abs.js -> skip
            LovelaceResource("/local/shared.js?v=2", "module"), // distinct ?v= -> kept (matches browser ES module map & HA)
            LovelaceResource("/local/style.css", "css"), // stylesheet -> kept
            LovelaceResource("/local/only-lovelace.js", "module"),
        )
        val merged = HaResources.merge(extra, lovelace, origin)
        assertEquals(
            listOf(
                LovelaceResource("/extra/first.js", "module"),
                LovelaceResource("/local/shared.js?v=1", "module"),
                LovelaceResource("$origin/local/abs.js", "module"),
                LovelaceResource("/local/shared.js?v=2", "module"),
                LovelaceResource("/local/style.css", "css"),
                LovelaceResource("/local/only-lovelace.js", "module"),
            ),
            merged,
        )
    }

    @Test
    fun trustChecksMatchVitroIslandServerAndRejectUnsafeOrBuiltInUrls() {
        val origin = FakeHaServer.BASE
        val candidates = listOf(
            "/acme_integration/card.js?v=1",
            "$origin/other_int/card.js",
            "https://cdn.example.com/card.js",
            "/auth/authorize.js",
            "/AUTH/token.js",
            "/__vitro/island/s0.js",
            "/local/../auth/token.js",
            "/local/%2e%2e/auth/token.js",
            "/local/a%2fb.js",
            "/local/a%5cb.js",
            "/local//double.js",
            "//cdn.example.com/proto-rel.js",
            "javascript:alert(1)",
            "data:text/javascript,alert(1)",
            "file:///etc/hosts",
            "/frontend_latest/app.abc123.js",
            "/frontend_es5/core.def456.js",
            "$origin/frontend_latest/core.abc123.js",
            "/",
            "$origin/",
            "https://cdn.example.com/",
        )
        val page = startPage20261125(candidates)
        val parsed = HaStartPage.extraModules(page, origin)
        assertEquals(
            listOf(
                "/acme_integration/card.js?v=1",
                "$origin/other_int/card.js",
                "https://cdn.example.com/card.js",
            ),
            parsed,
        )
        // Same proxy reach as Lovelace resources: only safe same-origin folders open; external CDN gets zero proxy reach.
        assertEquals(
            setOf("/acme_integration/", "/other_int/"),
            VitroIslandServer.resourcePaths(parsed, origin),
        )
        // Shared streaming parser (used by IconSetFiles) returns the exact same set.
        assertEquals(parsed, HaStartPage.imports(StringReader(page), origin))
    }

    @Test
    fun firstScreenDoesNotWaitForStartPageAndWarmStartHasNoSecondRebuild() {
        val mod = "/acme_integration/acme-card.js?v=1"
        val pageWithMod = startPage20261125(listOf(mod))
        val pageWithoutMod = startPage20261125(emptyList())

        // 1. Cold start: start page is blocked behind a latch, yet lovelace/resources delivers immediately.
        val releaseIndex = CountDownLatch(1)
        val indexStarted = CountDownLatch(1)
        HaFrontend.fetch = { url ->
            if (url == "${FakeHaServer.BASE}/") {
                indexStarted.countDown()
                assertTrue(releaseIndex.await(5, TimeUnit.SECONDS))
                pageWithMod.toByteArray()
            } else null
        }
        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "/local/lovelace-card.js", "type": "module"}]""")
        val coldDelivered = CopyOnWriteArrayList<List<LovelaceResource>>()
        val coldClient = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    coldDelivered += resources
                }
            },
        ).also { clients += it }
        coldClient.start(null)
        awaitCondition("cold lovelace/resources delivered without waiting for /") { coldDelivered.isNotEmpty() }
        assertEquals(
            listOf(LovelaceResource("/local/lovelace-card.js", "module")),
            coldDelivered.first(),
        )
        assertTrue("start page fetch began", indexStarted.await(5, TimeUnit.SECONDS))
        releaseIndex.countDown()
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("merged resources delivered once / returned") { coldDelivered.size == 2 }
        val mergedCold = coldDelivered.last() as LovelaceResourceList
        assertEquals(
            listOf(
                LovelaceResource(mod, "module"),
                LovelaceResource("/local/lovelace-card.js", "module"),
            ),
            mergedCold.toList(),
        )
        assertEquals(listOf(mod), mergedCold.extraModules)
        coldClient.close()

        // 2. Warm start: persist merged resources in WarmDashboardCache; next client seeds extra modules
        // before connecting, so unchanged start page triggers zero second delivery / zero rebuild.
        val cache = WarmDashboardCache(warmCacheDir)
        val key = WarmDashboardCache.Key.of(FakeHaServer.BASE, "user-1")!!
        cache.putResources(key, mergedCold)
        val loadedBundle = AtomicReference<WarmDashboardCache.Bundle>()
        val loadDone = CountDownLatch(1)
        cache.load(key, null) { loadedBundle.set(it); loadDone.countDown() }
        assertTrue(loadDone.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(mod), loadedBundle.get().resources!!.extraModules)

        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") pageWithMod.toByteArray() else null }
        val warmDelivered = CopyOnWriteArrayList<List<LovelaceResource>>()
        val warmClient = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    warmDelivered += resources
                }
            },
        ).also { clients += it }
        warmClient.seedExtraModules(loadedBundle.get().resources!!.extraModules)
        warmClient.start(null)
        awaitCondition("warm resources delivered") { warmDelivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("unchanged warm start must deliver once (no second rebuild)", 1, warmDelivered.size)
        assertEquals(mergedCold.toList(), warmDelivered.single())
        warmClient.close()

        // 3. Module removed in HA: next live `/` on a RUNNING HA clears it from delivered resources and WarmDashboardCache.
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"RUNNING","unit_system":{"temperature":"°C"}}""")
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") pageWithoutMod.toByteArray() else null }
        val removedDelivered = CopyOnWriteArrayList<List<LovelaceResource>>()
        val removedClient = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    removedDelivered += resources
                    cache.putResources(key, resources)
                }
            },
        ).also { clients += it }
        removedClient.seedExtraModules(loadedBundle.get().resources!!.extraModules)
        removedClient.start(null)
        awaitCondition("removal updated resources") {
            removedDelivered.lastOrNull() == listOf(LovelaceResource("/local/lovelace-card.js", "module"))
        }
        assertTrue(HaFrontend.awaitIdle())
        val afterRemoval = AtomicReference<WarmDashboardCache.Bundle>()
        val afterDone = CountDownLatch(1)
        cache.load(key, null) { afterRemoval.set(it); afterDone.countDown() }
        assertTrue(afterDone.await(5, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), afterRemoval.get().resources!!.extraModules)
        assertEquals(
            listOf(LovelaceResource("/local/lovelace-card.js", "module")),
            afterRemoval.get().resources!!.toList(),
        )
        removedClient.close()

        // 4. Sign-out removes warm cache completely (and FRONTEND_CACHE never stores extra_modules).
        cache.putResources(key, mergedCold)
        val flushed = CountDownLatch(1)
        cache.flush { flushed.countDown() }
        assertTrue(flushed.await(5, TimeUnit.SECONDS))
        val parentCache = warmCacheDir.parentFile!!
        val signOutWarmDir = File(parentCache, HaPageData.WARM_CACHE)
        val signOutCache = WarmDashboardCache(signOutWarmDir)
        val signOutKey = WarmDashboardCache.Key.of(FakeHaServer.BASE, "user-1")!!
        signOutCache.putResources(signOutKey, mergedCold)
        val flush2 = CountDownLatch(1)
        signOutCache.flush { flush2.countDown() }
        assertTrue(flush2.await(5, TimeUnit.SECONDS))
        assertTrue(HaPageData.forgetWarmStart(parentCache))
        assertFalse(signOutWarmDir.exists())
        assertTrue(
            "FRONTEND_CACHE must not persist extra_modules across sign-out",
            frontendCache.listFiles().orEmpty().none { it.isFile && it.readText().contains("extra_modules") },
        )

        // 5. Switch to another Home Assistant: HA A's extra modules never leak to HA B.
        val otherOrigin = "http://192.0.2.20:8123"
        val otherServer = FakeHaServer().also { servers += it }
        otherServer.resources = JSONArray()
        HaFrontend.fetch = { url -> if (url == "$otherOrigin/") pageWithoutMod.toByteArray() else null }
        val otherDelivered = CopyOnWriteArrayList<List<LovelaceResource>>()
        val otherClient = HaDashboardClient(
            haBase = otherOrigin,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = otherServer::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    otherDelivered += resources
                }
            },
        ).also { clients += it }
        otherClient.start(null)
        awaitCondition("other HA delivered resources") { otherDelivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals(emptyList<LovelaceResource>(), otherDelivered.last())
        otherClient.close()
    }

    @Test
    fun islandHtmlLoadsModulesAsyncSoASlowOrFailingModuleDoesNotBlockOtherCards() {
        val resources = listOf(
            LovelaceResource("/slow_integration/hang.js", "module"),
            LovelaceResource("/fast_integration/fast-card.js", "module"),
        )
        val ctx = VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = FakeHaServer.BASE,
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), dark = true),
            resources = resources,
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        val card = LovelaceParser.parseCard(JSONObject().put("type", "custom:fast-card"))
        val html = WebIslandPage.buildIslandHtml(ctx, card, base = "/cap")
        val slowIdx = html.indexOf("""<script type="module" async src="/cap/slow_integration/hang.js"></script>""")
        val fastIdx = html.indexOf("""<script type="module" async src="/cap/fast_integration/fast-card.js"></script>""")
        assertTrue("slow module must be async", slowIdx >= 0)
        assertTrue("fast module must be async", fastIdx > slowIdx)

        // Start-page failure also never blocks lovelace/resources delivery.
        HaFrontend.fetch = { null }
        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "/fast_integration/fast-card.js", "type": "module"}]""")
        val delivered = CopyOnWriteArrayList<List<LovelaceResource>>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources
                }
            },
        ).also { clients += it }
        client.start(null)
        awaitCondition("lovelace/resources delivered even when / fails") { delivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals(listOf(LovelaceResource("/fast_integration/fast-card.js", "module")), delivered.last())
    }

    @Test
    fun cardModAndBubbleCardViaExtraModuleUrlUpdateRoutesAndProbeBubbleModules() {
        val cardModUrl = "/hacsfiles/lovelace-card-mod/card-mod.js"
        val bubbleUrl = "/hacsfiles/Bubble-Card/bubble-card.js"
        val mushroomUrl = "/hacsfiles/lovelace-mushroom/mushroom.js"
        val page = startPage20261125(listOf(cardModUrl, bubbleUrl))
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") page.toByteArray() else null }

        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "$mushroomUrl", "type": "module"}]""")
        val probedUrls = CopyOnWriteArrayList<String>()
        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                }
            },
            fileProbe = { url ->
                probedUrls += url
                BubbleModules.FileProbe(200, "default:")
            },
        ).also { clients += it }
        client.start(null)
        awaitCondition("initial lovelace/resources delivered") { delivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("extra modules merged and BubbleModules probed") {
            delivered.any { it.any { r -> r.url == bubbleUrl } }
        }
        val merged = delivered.last()
        assertTrue("BubbleModules probe ran for extra_module_url Bubble Card", probedUrls.any { it.endsWith(BubbleModules.LEGACY_FILE) })
        assertTrue("Bubble modules detected via extra_module_url", merged.bubbleModules)

        val beforeScripts = IslandScripts.of(listOf(LovelaceResource(mushroomUrl, "module")))
        val afterScripts = IslandScripts.of(merged)
        val afterNoBubbleModules = IslandScripts.of(LovelaceResourceList(merged.toList(), bubbleModules = false))

        // 1. card-mod via extra_module_url:
        //    - IslandScripts.cardMod flips false -> true
        //    - WebIslandPage.cardModFallback flips from plain CSS fallback -> null (real card-mod runs in island)
        //    - HACS card with unsupported card_mod flips native -> WEB_ISLAND
        //    - Built-in card with unsupported card_mod still goes to HA's web view (WebFallback unchanged)
        assertFalse(beforeScripts.cardMod)
        assertTrue(afterScripts.cardMod)
        val mushroomCardMod = LovelaceParser.parseCard(
            JSONObject(
                """{"type":"custom:mushroom-entity-card","entity":"light.a","card_mod":{"style":"ha-card::after { content: 'x'; }"}}""",
            ),
        )
        assertEquals(CardTier.NATIVE_HACS, CardRouter.tier(mushroomCardMod, beforeScripts))
        assertEquals(CardTier.WEB_ISLAND, CardRouter.tier(mushroomCardMod, afterScripts))
        val plainStyleCard = LovelaceParser.parseCard(
            JSONObject("""{"type":"custom:acme-card","card_mod":{"style":"ha-card { color: red; }"}}"""),
        )
        fun islandCtx(res: List<LovelaceResource>) = VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = FakeHaServer.BASE,
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), dark = true),
            resources = res,
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        assertNotNull(WebIslandPage.cardModFallback(islandCtx(listOf(LovelaceResource(mushroomUrl, "module"))), plainStyleCard))
        assertNull(WebIslandPage.cardModFallback(islandCtx(merged), plainStyleCard))
        val modCardWrappingBuiltIn = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"cards":[{"type":"custom:mod-card","card":{"type":"tile","entity":"light.a"},"card_mod":{"style":"ha-card::after { content: 'x'; }"}}]}]}"""),
        ).views.single()
        assertNotNull("mod-card wrapping built-in with unsupported card_mod still falls back to HA web view", WebFallback.viewReason(modCardWrappingBuiltIn))
        val plainBuiltInCardMod = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"cards":[{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card::after { content: 'x'; }"}}]}]}"""),
        ).views.single()
        assertNull("plain built-in tile with unsupported card_mod stays native (WebFallback unchanged)", WebFallback.viewReason(plainBuiltInCardMod))

        // 2. Bubble Card via extra_module_url:
        //    - View with island-only Bubble card (e.g. slider/styles): web view (BubbleFallback) -> native view with Web Island
        //    - View with unsupported Bubble pop-up: web view (BubbleFallback) -> native view (pop-up opens via FrontendLinks)
        //    - Plain Bubble card when BubbleModules are active: native -> WEB_ISLAND
        val bubbleIslandView = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"cards":[{"type":"custom:bubble-card","entity":"switch.fan","sub_button":[{"entity":"switch.fan","sub_button_type":"slider"}]}]}]}"""),
        ).views.single()
        assertNotNull("before: Bubble sub-button slider view went to web view", BubbleFallback.reason(bubbleIslandView, beforeScripts))
        assertNull("after: Bubble sub-button slider view stays native with island", BubbleFallback.reason(bubbleIslandView, afterNoBubbleModules))
        assertNull("after (with modules): Bubble sub-button slider view stays native with island", BubbleFallback.reason(bubbleIslandView, afterScripts))

        val bubblePopUpView = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"cards":[{"type":"vertical-stack","cards":[{"type":"custom:bubble-card","card_type":"pop-up","hash":"#room","styles":"ha-card { color: red; }"}]}]}]}"""),
        ).views.single()
        assertNotNull("before: unsupported Bubble pop-up sent whole view to web view", BubbleFallback.reason(bubblePopUpView, beforeScripts))
        assertNull("after: view stays native and pop-up hands off on link tap", BubbleFallback.reason(bubblePopUpView, afterNoBubbleModules))
        assertFalse(FrontendLinks.opensPopUp("${FakeHaServer.BASE}/lovelace/0#room", bubblePopUpView, beforeScripts))
        assertTrue(FrontendLinks.opensPopUp("${FakeHaServer.BASE}/lovelace/0#room", bubblePopUpView, afterNoBubbleModules))

        val plainBubbleCard = LovelaceParser.parseCard(
            JSONObject("""{"type":"custom:bubble-card","card_type":"button","entity":"light.a"}"""),
        )
        assertEquals(CardTier.NATIVE_HACS, CardRouter.tier(plainBubbleCard, afterNoBubbleModules))
        assertEquals(CardTier.WEB_ISLAND, CardRouter.tier(plainBubbleCard, afterScripts))
    }

    @Test
    fun haRestartStartingKeepsKnownModulesAndRereadsOnRunningAndComponentLoadedOnOneConnection() {
        val keptMod = "/acme_integration/existing.js"
        val lateMod = "/acme_integration/late.js"
        val pageRef = AtomicReference(startPage20261125(emptyList()))
        val fetches = AtomicInteger()
        HaFrontend.fetch = { url ->
            if (url == "${FakeHaServer.BASE}/") {
                fetches.incrementAndGet()
                pageRef.get()?.toByteArray()
            } else null
        }

        val server = FakeHaServer().also { servers += it }
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"STARTING","unit_system":{"temperature":"°C"}}""")
        server.resources = JSONArray()
        val cache = WarmDashboardCache(warmCacheDir)
        val key = WarmDashboardCache.Key.of(FakeHaServer.BASE, "u1")!!

        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                    cache.putResources(key, resources)
                }
            },
        ).also { clients += it }
        client.seedExtraModules(listOf(keptMod))
        client.start(null)

        awaitCondition("initial delivery while HA is STARTING") { delivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        // `/` returned empty while HA was STARTING: known module MUST NOT be dropped or wiped from warm cache.
        assertEquals(listOf(LovelaceResource(keptMod, "module")), delivered.last().toList())
        assertEquals(listOf(keptMod), delivered.last().extraModules)

        // Now HA finishes starting and exposes both modules on `/`, firing core_config_updated -> RUNNING on the SAME connection.
        awaitCondition("core_config_updated subscribed") { server.eventSubscriptionId("core_config_updated") != null }
        val fetchesBeforeRunning = fetches.get()
        pageRef.set(startPage20261125(listOf(keptMod, lateMod)))
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"RUNNING","unit_system":{"temperature":"°C"}}""")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("re-read / on RUNNING delivers late module on same connection") {
            delivered.lastOrNull()?.map { it.url } == listOf(keptMod, lateMod)
        }
        assertTrue("re-read / after RUNNING", fetches.get() > fetchesBeforeRunning)

        // Even after RUNNING, a dynamically loaded integration firing component_loaded triggers another `/` read on the same connection.
        awaitCondition("component_loaded subscribed") { server.eventSubscriptionId("component_loaded") != null }
        val dynamicMod = "/acme_integration/dynamic.js"
        pageRef.set(startPage20261125(listOf(keptMod, lateMod, dynamicMod)))
        server.pushEvent(
            server.eventSubscriptionId("component_loaded")!!,
            JSONObject().put("event_type", "component_loaded").put("data", JSONObject().put("component", "acme_dynamic")),
        )
        awaitCondition("component_loaded settle re-reads / on same connection") {
            delivered.lastOrNull()?.map { it.url } == listOf(keptMod, lateMod, dynamicMod)
        }
        client.close()

        // Also verify a failed initial `/` read is retried once HA transitions to RUNNING.
        HaFrontend.reset()
        val failServer = FakeHaServer().also { servers += it }
        failServer.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"STARTING","unit_system":{"temperature":"°C"}}""")
        failServer.resources = JSONArray()
        pageRef.set(null)
        val retryDelivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val retryClient = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = failServer::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    retryDelivered += resources as LovelaceResourceList
                }
            },
        ).also { clients += it }
        retryClient.start(null)
        awaitCondition("initial empty resources") { retryDelivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("retry server core_config_updated subscribed") { failServer.eventSubscriptionId("core_config_updated") != null }
        pageRef.set(startPage20261125(listOf(lateMod)))
        failServer.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"RUNNING","unit_system":{"temperature":"°C"}}""")
        failServer.pushEvent(failServer.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("failed / retried on RUNNING") {
            retryDelivered.lastOrNull()?.map { it.url } == listOf(lateMod)
        }
        retryClient.close()
    }

    @Test
    fun loginPage200WithoutAppHashDoesNotWipeKnownModulesOrLoadItsScripts() {
        val known = "/acme_integration/known.js"
        val loginPage = """<!DOCTYPE html><html><head><title>Sign in</title></head><body><script>import("/proxy/evil.js")</script></body></html>"""
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") loginPage.toByteArray() else null }

        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray()
        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                }
            },
        ).also { clients += it }
        client.seedExtraModules(listOf(known))
        client.start(null)
        awaitCondition("initial delivery") { delivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("200 login page must not wipe known modules or inject /proxy/evil.js", listOf(known), delivered.last().map { it.url })
        assertEquals(1, delivered.size)
        client.close()
    }

    @Test
    fun crossOriginRedirectIsRefusedAndNeverFetchesForeignHostOrLoadsForeignScript() {
        val pool = Executors.newCachedThreadPool()
        val foreignHit = AtomicBoolean(false)
        val foreignServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val haServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        try {
            pool.execute {
                runCatching {
                    foreignServer.accept().use { s ->
                        foreignHit.set(true)
                        val body = startPage20261125(listOf("http://127.0.0.1:${foreignServer.localPort}/steal.js")).toByteArray()
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(resp.toByteArray() + body)
                    }
                }
            }
            pool.execute {
                repeat(3) {
                    runCatching {
                        haServer.accept().use { s ->
                            val reqLine = s.getInputStream().bufferedReader().readLine().orEmpty()
                            val path = reqLine.split(' ').getOrNull(1).orEmpty()
                            if (path == "/same-origin") {
                                val resp = "HTTP/1.1 302 Found\r\nLocation: /ok\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                s.getOutputStream().write(resp.toByteArray())
                            } else if (path == "/ok") {
                                val body = "ok".toByteArray()
                                val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                s.getOutputStream().write(resp.toByteArray() + body)
                            } else {
                                val resp = "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${foreignServer.localPort}/login\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                s.getOutputStream().write(resp.toByteArray())
                            }
                        }
                    }
                }
            }
            val redirectResult = HaFrontend.httpGet("http://127.0.0.1:${haServer.localPort}/")
            assertNull("cross-origin redirect must be rejected", redirectResult)
            assertFalse("foreign host must never even be contacted", foreignHit.get())

            // Same-origin redirect still succeeds.
            assertEquals("ok", HaFrontend.httpGet("http://127.0.0.1:${haServer.localPort}/same-origin")?.toString(Charsets.UTF_8))
        } finally {
            runCatching { haServer.close() }
            runCatching { foreignServer.close() }
            pool.shutdownNow()
        }
    }

    @Test
    fun sameExtraModulesInDifferentOrderKeepPreviousOrderWithNoRebuild() {
        val a = "/acme_integration/a.js"
        val b = "/acme_integration/b.js"
        val c = "/acme_integration/c.js"
        // Reversed order on start page (simulating HA's unordered frozenset) against seeded [a, b, c].
        val permutedPage = startPage20261125(listOf(c, a, b))
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") permutedPage.toByteArray() else null }

        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "/local/lovelace.js", "type": "module"}]""")
        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                }
            },
        ).also { clients += it }
        client.seedExtraModules(listOf(a, b, c))
        client.start(null)
        awaitCondition("initial delivery") { delivered.isNotEmpty() }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("reordered same module set must not cause a second delivery/rebuild", 1, delivered.size)
        assertEquals(listOf(a, b, c), delivered.single().extraModules)
        assertEquals(listOf(a, b, c, "/local/lovelace.js"), delivered.single().map { it.url })
        client.close()
    }

    @Test
    fun warmSeedArrivingAfterLovelaceResourcesThroughRealWarmStartMergesAndDelivers() {
        val mod = "/acme_integration/warm-late.js"
        // Hold `/` so live start page has not answered yet when WarmStart.loaded runs after lovelace/resources.
        val releaseIndex = CountDownLatch(1)
        HaFrontend.fetch = { url ->
            if (url == "${FakeHaServer.BASE}/") {
                releaseIndex.await(5, TimeUnit.SECONDS)
                startPage20261125(listOf(mod)).toByteArray()
            } else null
        }

        // Pre-populate WarmDashboardCache with the extra module for this origin & JWT sign-in.
        val jwt = "eyJhbGciOiJIUzI1NiJ9." +
            android.util.Base64.encodeToString(
                """{"iss":"signin-extra-warm"}""".toByteArray(),
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP,
            ) + ".c2ln"
        val cache = WarmDashboardCache(warmCacheDir)
        val key = WarmDashboardCache.Key.of(FakeHaServer.BASE, VitroCardContext.tokenSignIn(jwt))!!
        cache.putResources(
            key,
            LovelaceResourceList(
                listOf(LovelaceResource(mod, "module"), LovelaceResource("/local/card.js", "module")),
                bubbleModules = false,
                extraModules = listOf(mod),
            ),
        )
        val flushed = CountDownLatch(1)
        cache.flush { flushed.countDown() }
        assertTrue(flushed.await(5, TimeUnit.SECONDS))

        val server = FakeHaServer().also { servers += it }
        server.acceptedTokens = setOf(jwt)
        server.resources = JSONArray("""[{"url": "/local/card.js", "type": "module"}]""")
        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val view = VitroView(RuntimeEnvironment.getApplication(), EntityStore(), 0)
        lateinit var client: HaDashboardClient
        lateinit var warm: WarmStart
        client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(jwt)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                    warm.resources(resources)
                    view.resourcesList = resources
                }
            },
        ).also { clients += it }
        warm = WarmStart(
            cache = cache,
            origin = FakeHaServer.BASE,
            firstPath = null,
            view = view,
            current = { true },
            client = { client },
            post = { it() },
            viewPath = { null },
            follow = { _, _ -> },
            show = { _, _ -> },
        )

        // 1. Live lovelace/resources answers FIRST (before WarmStart.token / WarmStart.loaded runs!).
        client.start(null)
        awaitCondition("lovelace/resources answered before WarmStart.loaded") { delivered.isNotEmpty() }
        assertEquals(listOf("/local/card.js"), delivered.first().map { it.url })

        // 2. Now real WarmStart.token -> cache.load -> WarmStart.loaded runs AFTER lovelace/resources!
        warm.token(jwt)
        awaitCondition("WarmStart.loaded seeded extra module and delivered merged resources") {
            delivered.lastOrNull()?.map { it.url } == listOf(mod, "/local/card.js")
        }
        assertEquals(listOf(mod), delivered.last().extraModules)
        assertEquals(listOf(mod, "/local/card.js"), view.resourcesList.map { it.url })

        // 3. When live `/` finally returns the same module, no extra delivery occurs.
        val countBeforeLive = delivered.size
        releaseIndex.countDown()
        assertTrue(HaFrontend.awaitIdle())
        assertEquals(countBeforeLive, delivered.size)
        client.close()
    }

    @Test
    fun lateStartPageAnswerAfterHomeSwitchWhileOldClientStillBusyIsDropped() {
        val homeA = FakeHaServer.BASE
        val homeB = "http://192.0.2.20:8123"
        val modA = "/home_a/card.js"
        val modB = "/home_b/card.js"
        val homeAStarted = CountDownLatch(1)
        val releaseHomeA = CountDownLatch(1)

        HaFrontend.fetch = { url ->
            when (url) {
                "$homeA/" -> {
                    homeAStarted.countDown()
                    releaseHomeA.await(5, TimeUnit.SECONDS)
                    startPage20261125(listOf(modA)).toByteArray()
                }
                "$homeB/" -> startPage20261125(listOf(modB)).toByteArray()
                else -> null
            }
        }

        val serverA = FakeHaServer().also { servers += it }
        serverA.resources = JSONArray()
        val serverB = FakeHaServer().also { servers += it }
        serverB.resources = JSONArray()
        val deliveredA = CopyOnWriteArrayList<LovelaceResourceList>()
        val deliveredB = CopyOnWriteArrayList<LovelaceResourceList>()

        val clientA = HaDashboardClient(
            haBase = homeA,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = serverA::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    deliveredA += resources as LovelaceResourceList
                }
            },
        ).also { clients += it }
        clientA.start(null)
        awaitCondition("clientA initial lovelace/resources") { deliveredA.isNotEmpty() }
        assertTrue("clientA started reading homeA /", homeAStarted.await(5, TimeUnit.SECONDS))

        // Switch to homeB while clientA is still busy and NOT closed yet!
        val clientB = HaDashboardClient(
            haBase = homeB,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = serverB::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    deliveredB += resources as LovelaceResourceList
                }
            },
        ).also { clients += it }
        clientB.start(null)
        // Release clientA's late `/` answer now that clientB owns HaFrontend.
        releaseHomeA.countDown()
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("clientB received only homeB's extra module") {
            deliveredB.lastOrNull()?.map { it.url } == listOf(modB)
        }
        assertTrue("clientA must not receive late homeA module after losing ownership", deliveredA.none { it.any { r -> r.url == modA } })
        assertTrue("clientB must never receive homeA's module", deliveredB.none { it.any { r -> r.url == modA } })
        clientA.close()
        clientB.close()
    }

    @Test
    fun socketDropDuringBubbleProbeStartDoesNotTurnBubbleModulesOn() {
        val bubbleUrl = "/hacsfiles/Bubble-Card/bubble-card.js"
        val delivered = CopyOnWriteArrayList<LovelaceResourceList>()
        val closed = AtomicBoolean(false)
        // Closed transport: request() returns -1 (socket dropped before probe could be sent).
        val transport = HaWsTransport(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            connect = { throw java.io.IOException("disconnected") },
            closed = closed,
            authTimeoutMs = 5_000,
            tokenWaitMs = 5_000,
            keepAliveMs = 30_000,
            pongTimeoutMs = 5_000,
            scheduler = null,
            events = object : HaWsTransport.Events {
                override fun onAuthenticated(authOk: JSONObject) {}
                override fun onAuthRequired() {}
                override fun onDisconnected(reason: String) {}
                override fun onGenerationEnded(gen: Int) {}
                override fun onConnectionEnded(gen: Int) {}
            },
        )
        val haResources = HaResources(
            haBase = FakeHaServer.BASE,
            origin = FakeHaServer.BASE,
            transport = transport,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources as LovelaceResourceList
                }
            },
            closed = closed,
            fileProbe = { BubbleModules.FileProbe(404) },
        )
        try {
            // Directly trigger Bubble probe on a disconnected transport where transport.request returns -1:
            // previously `if (sent < 0) answer(true)` spuriously delivered bubbleModules=true.
            val list = listOf(LovelaceResource(bubbleUrl, "module"))
            haResources.deliverResources(list, listOf(bubbleUrl), revision = 0)
            assertTrue("disconnected socket must not spuriously deliver bubbleModules=true", delivered.isEmpty())
        } finally {
            haResources.close()
            transport.close()
        }
    }

    @Test
    fun concurrentDeliveriesNeverDeliverOlderRevisionAfterNewer() {
        val mod1 = "/acme/one.js"
        val mod2 = "/acme/two.js"
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<List<String>>()
        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "/local/base.js", "type": "module"}]""")
        HaFrontend.fetch = { null }
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    val urls = resources.map { it.url }
                    if (urls.contains(mod1) && !urls.contains(mod2)) {
                        firstEntered.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                    }
                    delivered += urls
                }
            },
        ).also { clients += it }
        client.start(null)
        awaitCondition("base resources delivered") { delivered.isNotEmpty() }
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.execute { client.seedExtraModules(listOf(mod1)) }
            assertTrue("first delivery entered listener", firstEntered.await(5, TimeUnit.SECONDS))
            // Second update arrives while first listener invocation is still running.
            client.seedExtraModules(listOf(mod1, mod2))
            releaseFirst.countDown()
            awaitCondition("second delivery lands after first") {
                delivered.lastOrNull() == listOf(mod1, mod2, "/local/base.js")
            }
            assertEquals(listOf(mod1, mod2, "/local/base.js"), delivered.last())
        } finally {
            pool.shutdownNow()
            client.close()
        }
    }

    @Test
    fun startPageReadStartedWhileStartingAndAnsweringAfterRunningNeverDropsKnownModules() {
        val keptMod = "/acme_integration/kept.js"
        val newMod = "/acme_integration/new.js"
        val firstFetchEntered = CountDownLatch(1)
        val releaseFirstFetch = CountDownLatch(1)
        val fetchCount = AtomicInteger(0)

        // First `/` read starts while HA is STARTING and is held open until after HA transitions to RUNNING.
        // Its stale response omits keptMod; the queued post-RUNNING re-read returns [keptMod, newMod].
        HaFrontend.fetch = { url ->
            if (url == "${FakeHaServer.BASE}/") {
                val n = fetchCount.incrementAndGet()
                if (n == 1) {
                    firstFetchEntered.countDown()
                    releaseFirstFetch.await(5, TimeUnit.SECONDS)
                    startPage20261125(emptyList()).toByteArray()
                } else {
                    startPage20261125(listOf(keptMod, newMod)).toByteArray()
                }
            } else null
        }

        val server = FakeHaServer().also { servers += it }
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"STARTING","unit_system":{"temperature":"°C"}}""")
        server.resources = JSONArray()
        val delivered = CopyOnWriteArrayList<List<String>>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources.map { it.url }
                }
            },
        ).also { clients += it }

        client.seedExtraModules(listOf(keptMod))
        client.start(null)
        assertTrue("first / read entered while STARTING", firstFetchEntered.await(5, TimeUnit.SECONDS))
        awaitCondition("initial delivery with keptMod") { delivered.isNotEmpty() }
        awaitCondition("core_config_updated subscribed") { server.eventSubscriptionId("core_config_updated") != null }

        // Transition HA to RUNNING while the first `/` read is still in flight; a fresh `/` read is queued behind it.
        val runningConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"RUNNING","unit_system":{"temperature":"°C"}}""")
        server.haConfig = runningConfig
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("client received RUNNING core config") { client.haConfig?.optString("state") == "RUNNING" }

        // Release the stale in-flight read (missing keptMod); keptMod must NEVER drop before the post-RUNNING read lands.
        releaseFirstFetch.countDown()
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("post-RUNNING re-read delivered both modules") {
            delivered.lastOrNull() == listOf(keptMod, newMod)
        }
        assertTrue("known module must never disappear from any delivered list: $delivered", delivered.all { keptMod in it })
        assertTrue("re-read ran after RUNNING", fetchCount.get() >= 2)
        client.close()
    }

    @Test
    fun nullOrNonRunningCoreConfigDoesNotConfirmOrDropKnownModules() {
        val keptMod = "/acme_integration/kept.js"
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") startPage20261125(emptyList()).toByteArray() else null }

        fun verifyDoesNotDrop(label: String, configure: (FakeHaServer) -> Unit) {
            HaFrontend.reset()
            val server = FakeHaServer().also { servers += it }
            server.resources = JSONArray()
            configure(server)
            val delivered = CopyOnWriteArrayList<List<String>>()
            val client = HaDashboardClient(
                haBase = FakeHaServer.BASE,
                tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
                store = EntityStore(),
                connect = server::connect,
                listener = object : HaDashboardClient.Listener {
                    override fun onResources(resources: List<LovelaceResource>) {
                        delivered += resources.map { it.url }
                    }
                },
            ).also { clients += it }
            client.seedExtraModules(listOf(keptMod))
            client.start(null)
            awaitCondition("$label initial delivery") { delivered.isNotEmpty() }
            assertTrue(HaFrontend.awaitIdle())
            assertEquals("$label must never drop known modules", listOf(keptMod), delivered.last())
            assertEquals("$label must not trigger a drop rebuild", 1, delivered.size)
            client.close()
        }

        verifyDoesNotDrop("get_config failed (null)") { it.failGetConfig = true }
        verifyDoesNotDrop("empty state") {
            it.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":""}""")
        }
        verifyDoesNotDrop("STOPPING state") {
            it.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"STOPPING"}""")
        }
        verifyDoesNotDrop("FINAL_WRITE state") {
            it.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"FINAL_WRITE"}""")
        }
    }

    @Test
    fun throwingListenerInEmitOrderedResetsDeliveringSoLaterDeliveriesStillRun() {
        val mod1 = "/acme/throw-first.js"
        val mod2 = "/acme/after-throw.js"
        val threw = AtomicBoolean(false)
        val delivered = CopyOnWriteArrayList<List<String>>()
        val server = FakeHaServer().also { servers += it }
        server.resources = JSONArray("""[{"url": "/local/base.js", "type": "module"}]""")
        HaFrontend.fetch = { null }
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    val urls = resources.map { it.url }
                    if (mod1 in urls && threw.compareAndSet(false, true)) {
                        throw IllegalStateException("listener boom")
                    }
                    delivered += urls
                }
            },
        ).also { clients += it }
        client.start(null)
        awaitCondition("initial base delivery") { delivered.isNotEmpty() }

        var caught: IllegalStateException? = null
        try {
            client.seedExtraModules(listOf(mod1))
        } catch (e: IllegalStateException) {
            caught = e
        }
        assertEquals("listener boom", caught?.message)
        // A later delivery must still succeed (delivering flag was reset on throw).
        client.seedExtraModules(listOf(mod1, mod2))
        assertEquals(listOf(mod1, mod2, "/local/base.js"), delivered.last())
        client.close()
    }

    @Test
    fun unknownStateAlwaysKeepsVerifiedListSoWarmSeedAddedBeforeRunningIsDroppedOnRunning() {
        val liveMod = "/acme_integration/live.js"
        val staleWarmMod = "/acme_integration/stale-warm.js"
        HaFrontend.fetch = { url -> if (url == "${FakeHaServer.BASE}/") startPage20261125(listOf(liveMod)).toByteArray() else null }

        // Start with get_config failing/absent so haState stays UNKNOWN while `/` answers with [liveMod] (nothing known before).
        val server = FakeHaServer().also { servers += it }
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":""}""")
        server.resources = JSONArray()
        val delivered = CopyOnWriteArrayList<List<String>>()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) {
                    delivered += resources.map { it.url }
                }
            },
        ).also { clients += it }

        client.start(null)
        awaitCondition("UNKNOWN / delivered liveMod") { delivered.lastOrNull() == listOf(liveMod) }
        assertTrue(HaFrontend.awaitIdle())
        awaitCondition("core_config_updated subscribed") { server.eventSubscriptionId("core_config_updated") != null }

        // Warm seed arrives after UNKNOWN `/` and adds staleWarmMod -> union is [liveMod, staleWarmMod].
        client.seedExtraModules(listOf(liveMod, staleWarmMod))
        assertEquals(listOf(liveMod, staleWarmMod), delivered.last())

        // Now HA reports RUNNING -> remembered UNKNOWN verified list [liveMod] confirms and drops staleWarmMod.
        server.haConfig = JSONObject("""{"location_name":"Test Home","time_zone":"UTC","state":"RUNNING"}""")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("RUNNING drops staleWarmMod using verified UNKNOWN list") {
            delivered.lastOrNull() == listOf(liveMod)
        }
        assertEquals(listOf(liveMod), delivered.last())
        client.close()
    }

    companion object {
        /** Real rendered script tail of `hass_frontend` 20260930.5 (`src/html/index.html.template`). */
        fun startPage20260930(extraModules: List<String>, extraJsEs5: List<String> = emptyList()): String {
            val mods = extraModules.joinToString("\n") { u ->
                """        // Caught, or the boot recovery guard reads it as a stale build.
        import("$u").catch(function (err) {
          console.error("Failed to load extra module $u", err);
        });"""
            }
            val es5 = extraJsEs5.joinToString("\n") { u -> """          _ls("$u");""" }
            return """<!DOCTYPE html><html><head><title>Home Assistant</title></head><body><home-assistant></home-assistant>""" +
                """<script crossorigin="use-credentials">isModern&&(import("/frontend_latest/core.d18c2184997b3d3d.js"),import("/frontend_latest/app.d6c28fc2e48aeea4.js"),window.customPanelJS="/frontend_latest/custom-panel.a9ef70d1e59d7041.js",window.latestJS=!0)</script>""" +
                """<script>$mods</script>""" +
                """<script>window.latestJS||(window.customPanelJS="/frontend_es5/custom-panel.044fc01998c2b489.js",_ls("/frontend_es5/core.40bd5de9a21ae47d.js",!0),_ls("/frontend_es5/app.d3e4e8b3523fb887.js",!0))</script>""" +
                """<script>if (!window.latestJS) {
$es5
        }</script></body></html>"""
        }

        /** Real rendered script tail of `hass_frontend` 20261028.8 (`src/html/index.html.template`). */
        fun startPage20261028(extraModules: List<String>, extraJsEs5: List<String> = emptyList()): String =
            startPageModernWrapper(
                core = "/frontend_latest/core.029a60ca115b44d9.js",
                app = "/frontend_latest/app.8ad4bce2a0adcd6a.js",
                customPanel = "/frontend_latest/custom-panel.4e91f1a0c3b20001.js",
                es5Core = "/frontend_es5/core.e5dbbcd21c472b3d.js",
                es5App = "/frontend_es5/app.ffb1940e4320a511.js",
                extraModules = extraModules,
                extraJsEs5 = extraJsEs5,
            )

        /** Real rendered script tail of `hass_frontend` 20261125.5 (`src/html/index.html.template`). */
        fun startPage20261125(extraModules: List<String>, extraJsEs5: List<String> = emptyList()): String =
            startPageModernWrapper(
                core = "/frontend_latest/core.a28be712a3d6952a.js",
                app = "/frontend_latest/app.f3f3475f96e7d7cd.js",
                customPanel = "/frontend_latest/custom-panel.d99be79437f83cb6.js",
                es5Core = "/frontend_es5/core.f1176acb68c133c2.js",
                es5App = "/frontend_es5/app.63de27300360b3e4.js",
                extraModules = extraModules,
                extraJsEs5 = extraJsEs5,
            )

        private fun startPageModernWrapper(
            core: String,
            app: String,
            customPanel: String,
            es5Core: String,
            es5App: String,
            extraModules: List<String>,
            extraJsEs5: List<String>,
        ): String {
            val mods = extraModules.joinToString("\n") { u ->
                """          // Caught, or the boot recovery guard reads it as a stale build.
          import("$u").catch(function (err) {
            console.error("Failed to load extra module $u", err);
          });"""
            }
            val es5 = extraJsEs5.joinToString("\n") { u -> """            _ls("$u");""" }
            return """<!DOCTYPE html><html><head><title>Home Assistant</title></head><body><home-assistant></home-assistant>""" +
                """<script crossorigin="use-credentials">isModern&&(import("$core"),import("$app"),window.customPanelJS="$customPanel",window.latestJS=!0)</script>""" +
                """<script>window.latestJS||function(){function t(){_ls("$es5Core",!0),_ls("$es5App",!0)}t()}()</script>""" +
                """<script>// The app entry calls this right after it installs the scoped custom
        // element registry polyfill, so extra modules define their elements in
        // the registry that the app uses.
        window.__haLoadExtraModules = function () {
$mods
          if (!window.latestJS) {
$es5
          }
        };
        if (window.__haScopedRegistryReady) {
          window.__haLoadExtraModules();
        }</script></body></html>"""
        }
    }
}
