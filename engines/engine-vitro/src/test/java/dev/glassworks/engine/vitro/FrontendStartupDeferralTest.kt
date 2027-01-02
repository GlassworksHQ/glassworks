/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Verifies Point 5:
 * - No `GET /` runs before the first paint when startup deferral is enabled.
 * - When `auth_ok`'s `ha_version` matches the cached frontend strings, `GET /` is skipped after first paint and
 *   scheduled for a later recheck instead; when `ha_version` changes, `GET /` runs after first paint.
 * - First-screen-only translation fetch loads only core + `lovelace`, leaving `config`/`history`/`logbook`/`energy`/
 *   `home` for after first paint without re-fetching core or `lovelace`.
 */
class FrontendStartupDeferralTest {
    private val origin = FakeHaServer.BASE
    private val server = FakeHaServer()
    private val served = HashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()
    private val clients = ArrayList<HaDashboardClient>()
    private lateinit var cache: File

    @Before
    fun setUp() {
        cache = Files.createTempDirectory("vitro-frontend-defer").toFile()
        HaFrontend.cacheDir = cache
        HaFrontend.reset()
        HaText.reset()
        asked.clear()
        HaFrontend.fetch = { url -> asked += url; served[url]?.toByteArray() }
        served["$origin/"] = """<html><script type="module" crossorigin src="/frontend_latest/core.c0ffee.js"></script><script type="module" crossorigin src="/frontend_latest/app.abc123.js"></script></html>"""
        served["$origin/frontend_latest/app.abc123.js"] =
            """const r=JSON.parse('{"fragments":["lovelace","config","history","logbook","energy","home"],"translations":{"en":{"nativeName":"English","hash":"e1"},"de":{"nativeName":"Deutsch","hash":"d1"}}}');"""
        served["$origin/static/translations/en-e1.json"] = """{"ui":{"common":{"cancel":"Cancel"}}}"""
        served["$origin/static/translations/lovelace/en-e1.json"] = """{"ui":{"panel":{"lovelace":{"cards":{"todo-list":{"add_item":"Add"}}}}}}"""
        served["$origin/static/translations/config/en-e1.json"] = """{"ui":{"panel":{"config":{"integrations":{"caption":"Integrations"}}}}}"""
        served["$origin/static/translations/history/en-e1.json"] = """{"ui":{"panel":{"history":{"sources_count":"Sources: {count}"}}}}"""
        served["$origin/static/translations/logbook/en-e1.json"] = """{"ui":{"panel":{"logbook":{"sources":"Sources"}}}}"""
        served["$origin/static/translations/energy/en-e1.json"] = """{"ui":{"panel":{"energy":{"title":{"electricity":"Electricity"}}}}}"""
        served["$origin/static/translations/home/en-e1.json"] = """{"ui":{"panel":{"home":{"banner":{"learn_more":"Learn more"}}}}}"""
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        HaFrontend.awaitIdle()
        HaFrontend.reset()
        HaFrontend.cacheDir = null
        server.shutdown()
        cache.deleteRecursively()
    }

    @Test
    fun noGetRootBeforeFirstPaintAndSkipsWhenHaVersionMatchesWithLaterRecheck() {
        // 1. Seed the disk cache for ha_version = 2026.11.0 via a full first run.
        val scheduled = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
        val first = HaDashboardClient(
            haBase = origin,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            scheduler = { delayMs, block -> scheduled += delayMs to block; true },
            deferUntilFirstPaint = true,
        ).also { clients += it }
        first.start("wall-test")
        awaitCondition("first client connected") { server.answered.contains("lovelace/config") }
        HaFrontend.awaitIdle()
        assertEquals("no GET / before first paint on first start", emptyList<String>(), asked.toList())

        // After first paint on uncached start, GET / runs and caches strings tagged with ha_version = 2026.11.0.
        first.onFirstPaint()
        awaitCondition("first start fetched index and translations") { HaFrontend.cachedMatchesVersion(origin, "en", "2026.11.0") }
        HaFrontend.awaitIdle()
        assertTrue("GET / ran after first paint", asked.any { it == "$origin/" })
        first.close()

        // 2. Cold restart against the SAME ha_version (2026.11.0): no GET / before OR right after first paint!
        asked.clear()
        scheduled.clear()
        val cold = HaDashboardClient(
            haBase = origin,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            scheduler = { delayMs, block -> scheduled += delayMs to block; true },
            deferUntilFirstPaint = true,
        ).also { clients += it }
        cold.start("wall-test")
        awaitCondition("cold client connected") { server.commands("lovelace/config").size >= 2 }
        HaFrontend.awaitIdle()
        assertEquals("no GET / before first paint on cold start", emptyList<String>(), asked.toList())

        cold.onFirstPaint()
        HaFrontend.awaitIdle()
        assertEquals("GET / skipped when ha_version matches cached strings", emptyList<String>(), asked.toList())

        // A delayed recheck WAS scheduled; firing it rechecks GET /.
        val recheck = scheduled.firstOrNull { it.first == 60_000L }
        assertTrue("scheduled a delayed recheck of /", recheck != null)
        recheck!!.second.invoke()
        awaitCondition("delayed recheck fetched /") { asked.any { it == "$origin/" } }
        cold.close()

        // 3. Upgrade to ha_version = 2026.12.0: version mismatch -> GET / runs after first paint!
        asked.clear()
        server.haVersion = "2026.12.0"
        val upgraded = HaDashboardClient(
            haBase = origin,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            scheduler = { delayMs, block -> scheduled += delayMs to block; true },
            deferUntilFirstPaint = true,
        ).also { clients += it }
        upgraded.start("wall-test")
        awaitCondition("upgraded client connected") { server.commands("lovelace/config").size >= 3 }
        HaFrontend.awaitIdle()
        assertEquals("still no GET / before first paint after upgrade", emptyList<String>(), asked.toList())

        upgraded.onFirstPaint()
        awaitCondition("GET / ran after first paint when ha_version changed") { asked.any { it == "$origin/" } }
    }

    /**
     * An integration added to a running Home Assistant can bring modules for its start page (`add_extra_js_url`), and one that
     * loads while it starts can too. The cached words are still of this release then, and say nothing about them.
     */
    @Test
    fun anIntegrationThatLoadsHasTheStartPageReadAgainThoughTheReleaseIsTheSame() {
        val clock = ManualClock()
        fun client() = HaDashboardClient(
            haBase = origin,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            scheduler = clock::schedule,
            deferUntilFirstPaint = true,
        ).also { clients += it }
        fun startPageReads(): Int { HaFrontend.awaitIdle(); return asked.count { it == "$origin/" } }
        fun loads(component: String) {
            val waiting = clock.waiting()
            server.pushEvent(
                server.eventSubscriptionId("component_loaded")!!,
                JSONObject().put("event_type", "component_loaded").put("data", JSONObject().put("component", component)),
            )
            awaitCondition("$component heard") { clock.waiting() > waiting }
            clock.advance(500)
        }

        val first = client()
        first.start("wall-test")
        awaitCondition("first client connected") { server.commands("lovelace/config").isNotEmpty() }
        first.onFirstPaint()
        awaitCondition("words cached") { HaFrontend.cachedMatchesVersion(origin, "en", "2026.11.0") }
        first.close()

        // Running for longer than the one look a minute after the start.
        asked.clear()
        val running = client()
        running.start("wall-test")
        awaitCondition("second client connected") { server.commands("lovelace/config").size >= 2 }
        running.onFirstPaint()
        assertEquals("the cache is of this release", 0, startPageReads())
        clock.advance(60_000)
        assertEquals("the look a minute later", 1, startPageReads())
        loads("acme_added")
        assertEquals("the added integration's modules", 2, startPageReads())
        running.close()

        // Loaded before the first paint: read as soon as the page is there, not a minute later.
        asked.clear()
        val starting = client()
        val before = server.sockets.size
        starting.start("wall-test")
        // On its own connection: the client before it can have asked for the dashboard more than once.
        awaitCondition("third client connected") {
            server.sockets.size > before && server.eventSubscriptionId("component_loaded") != null && server.lastId("lovelace/config") != null
        }
        loads("acme_starting")
        assertEquals("nothing before the first paint", 0, startPageReads())
        starting.onFirstPaint()
        assertEquals("right after it", 1, startPageReads())
    }

    @Test
    fun firstScreenOnlyDefersNonDashboardFragmentsAndReusesPartialTableLater() {
        val owner = Any()
        HaFrontend.claim(owner, origin)
        HaFrontend.ensure(owner, origin, "en", revalidate = true, haVersion = "2026.11.0", firstScreenOnly = true) {}
        assertTrue(HaFrontend.awaitIdle())

        assertTrue("fetched core translations", asked.contains("$origin/static/translations/en-e1.json"))
        assertTrue("fetched lovelace fragment", asked.contains("$origin/static/translations/lovelace/en-e1.json"))
        for (deferred in listOf("config", "history", "logbook", "energy", "home")) {
            assertFalse("must defer $deferred fragment before first paint", asked.any { it.contains("/$deferred/") })
        }
        assertEquals("Add", HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"))
        assertFalse("not marked complete until deferred fragments arrive", HaFrontend.cachedMatchesVersion(origin, "en", "2026.11.0"))

        // Full pass after first paint fetches ONLY the deferred fragments (reusing core + lovelace from PartialTable).
        asked.clear()
        HaFrontend.ensure(owner, origin, "en", revalidate = true, haVersion = "2026.11.0", firstScreenOnly = false) {}
        assertTrue(HaFrontend.awaitIdle())

        assertFalse("core not re-downloaded", asked.contains("$origin/static/translations/en-e1.json"))
        assertFalse("lovelace not re-downloaded", asked.contains("$origin/static/translations/lovelace/en-e1.json"))
        for (deferred in listOf("config", "history", "logbook", "energy", "home")) {
            assertTrue("fetched deferred $deferred fragment after first paint", asked.any { it.contains("/$deferred/") })
        }
        assertTrue("cache complete and tagged with ha_version", HaFrontend.cachedMatchesVersion(origin, "en", "2026.11.0"))
        assertEquals("Learn more", HaText.ui("ui.panel.home.banner.learn_more"))
    }
}
