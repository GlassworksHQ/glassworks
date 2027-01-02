/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.WebIslandPage
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * HA's frontend strings come from the signed-in HA, the way HA's page loads them: the app bundle's
 * `translationMetadata`, then `/static/translations/<lang>-<hash>.json` and the fragments Vitro uses, cached per frontend
 * version and language, and read from that cache when HA can't be reached.
 */
class HaFrontendTest {
    private val origin = "http://homeassistant.local:8123"
    private val served = HashMap<String, String>()
    private val asked = ArrayList<String>()
    private lateinit var cache: File

    @Before fun setUp() {
        cache = Files.createTempDirectory("vitro-frontend").toFile()
        HaFrontend.cacheDir = cache
        HaFrontend.reset()
        HaText.reset()
        HaFrontend.fetch = { url -> asked += url; served[url]?.toByteArray() }
        served["$origin/"] = """<html><script type="module" crossorigin src="/frontend_latest/core.c0ffee.js"></script>
            <script type="module" crossorigin src="/frontend_latest/app.abc123.js"></script></html>"""
        served["$origin/frontend_latest/app.abc123.js"] = """let a=1;const r=JSON.parse('{"fragments":["lovelace","config","history","logbook","map"],"translations":{""" +
            """"en":{"nativeName":"English","hash":"e1"},"de":{"nativeName":"Deutsch","hash":"d1"},"pt-BR":{"nativeName":"Português","hash":"p1"}}}');"""
        served["$origin/static/translations/de-d1.json"] = """{"state":{"default":{"unavailable":"Nicht verfügbar"}},"ui":{"common":{"cancel":"Abbrechen"}}}"""
        served["$origin/static/translations/lovelace/de-d1.json"] =
            """{"ui":{"panel":{"lovelace":{"cards":{"todo-list":{"add_item":"Eintrag hinzufügen"}}}}}}"""
        served["$origin/static/translations/en-e1.json"] = """{"state":{"default":{"unavailable":"Unavailable"}}}"""
        served["$origin/static/translations/config/de-d1.json"] =
            """{"ui":{"panel":{"config":{"integrations":{"caption":"Integrationen"},"devices":{"unnamed_device":"Unbenannter {type}","type":{"device":"Gerät","service":"Dienst"}},"automation":{"caption":"Automatisierungen"}}}}}"""
        listOf("en-e1", "de-d2", "en-e2").forEach { served["$origin/static/translations/config/$it.json"] = "{}" }
        served["$origin/static/translations/history/de-d1.json"] =
            """{"ui":{"panel":{"history":{"sources_count":"Quellen: {count}"}}}}"""
        served["$origin/static/translations/logbook/de-d1.json"] =
            """{"ui":{"panel":{"logbook":{"sources":"Quellen"}}}}"""
        served["$origin/static/translations/map/de-d1.json"] = "{}"
    }

    /** The welcome's two texts are in a file of Home's own, which Home Assistant's page loads with the panel. */
    @Test
    fun homesWelcomeComesFromItsOwnFile() {
        served["$origin/frontend_latest/app.abc123.js"] = served.getValue("$origin/frontend_latest/app.abc123.js").replace("\"map\"]", "\"home\"]")
        served["$origin/static/translations/home/de-d1.json"] = """{"ui":{"panel":{"home":{"banner":{"learn_more":"Weitere Informationen"}}}}}"""
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Weitere Informationen", HaText.ui("ui.panel.home.banner.learn_more"))
    }

    private fun dashboard() = HaDashboardClient(
        haBase = origin, store = EntityStore(), listener = object : HaDashboardClient.Listener {},
        tokenProvider = { _, done -> done(HaToken.SignedOut("offline")) },
    ).also { it.start(null) }

    @Test
    fun closingTheLastDashboardDropsBothReferencesAndRejectsItsLateRead() {
        fun references() = listOf("owner", "extraModulesListener").count {
            HaFrontend::class.java.getDeclaredField(it).apply { isAccessible = true }.get(HaFrontend) != null
        }
        val client = dashboard()
        val started = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        var installs = 0
        try {
            assertEquals(2, references())
            HaFrontend.fetch = { url -> started.countDown(); await(resume); served[url]?.toByteArray() }
            HaFrontend.ensure(client, origin, "de") { installs++ }
            await(started)
        } finally {
            client.close()
            resume.countDown()
        }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals(0, references())
        assertEquals(0, installs)
        assertNull(HaFrontend.appliedApp())
    }

    @Test
    fun closingAnEarlierDashboardLeavesTheNewOwnersStringsAndModulesAlone() {
        val old = dashboard()
        val current = dashboard()
        var modules = 0
        var installs = 0
        try {
            HaFrontend.claim(current, origin) { _, _ -> modules++ }
            old.close()
            HaFrontend.ensure(current, origin, "de") { installs++ }
            assertTrue(HaFrontend.awaitIdle())
            assertEquals(1, modules)
            assertEquals(1, installs)
        } finally {
            current.close()
        }
        HaFrontend.ensure(current, origin, "de", revalidate = true) {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("no module callback after close", 1, modules)
        assertEquals("de", HaText.language)
    }

    @Test
    fun theAppliedBuildFollowsWhatHaServesAfterACachedStartFromTheBuildBefore() {
        // #2882: the device run's fake switches HA releases on one origin. A new client's start installs the build this
        // origin served last, from the cache; its connection's read then installs the build HA serves now.
        val first = Any()
        HaFrontend.claim(first, origin)
        HaFrontend.ensure(first, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("abc123", HaFrontend.appliedApp())
        served["$origin/"] = served.getValue("$origin/").replace("app.abc123.js", "app.def456.js")
        served["$origin/frontend_latest/app.def456.js"] = served.getValue("$origin/frontend_latest/app.abc123.js").replace("\"d1\"", "\"d9\"")
        for (path in listOf("", "lovelace/", "config/", "history/", "logbook/", "map/")) {
            served["$origin/static/translations/${path}de-d9.json"] = served["$origin/static/translations/${path}de-d1.json"] ?: "{}"
        }
        val next = Any()
        HaFrontend.claim(next, origin)
        HaFrontend.ensureCached(next, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("the cached start: the build before", "abc123", HaFrontend.appliedApp())
        // As every connection asks (HaBootstrapMetadata.onAuthenticatedBeforeEntities): HA's index read again.
        HaFrontend.ensure(next, origin, "de", revalidate = true) {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("def456", HaFrontend.appliedApp())
        HaText.reset()
        assertNull("strings that changed since aren't that build's", HaFrontend.appliedApp())
    }

    @Test
    fun theInstalledTableHasEnergyAndBothRecorderPanelsEvenWithoutTheHostFixtures() {
        val app = "$origin/frontend_latest/app.abc123.js"
        served[app] = served.getValue(app).replace("\"map\"", "\"energy\",\"map\"")
        served["$origin/static/translations/energy/de-d1.json"] =
            """{"ui":{"panel":{"energy":{"title":{"electricity":"Strom"}}}}}"""
        assertTrue(HaFrontend.load(origin, "de"))
        // HaText.ui would silently supply a missing translation from the host test classpath.
        fun checkWords() {
            val words = HaText.installed()
            assertEquals("Quellen: {count}", words["ui.panel.history.sources_count"])
            assertEquals("Quellen", words["ui.panel.logbook.sources"])
            assertEquals("Strom", words["ui.panel.energy.title.electricity"])
            assertEquals("Abbrechen", words["ui.common.cancel"])
        }
        checkWords()
        assertFalse(asked.any { "/map/" in it })
        HaText.reset()
        asked.clear()
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertTrue(asked.isEmpty())
        checkWords()
    }

    @Test
    fun aV5TableStillServesOfflineAndIsReplacedWhenThePanelWordsArrive() {
        assertTrue(HaFrontend.load(origin, "de"))
        File(cache, "strings-v7-de-d1.json").delete()
        File(cache, "strings-v6-de-d1.json").writeText("""{"ui.common.cancel":"Alt"}""")
        val client = Any()
        HaFrontend.claim(client, origin)
        HaFrontend.ensureCached(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("Alt", HaText.installed()["ui.common.cancel"])
        HaFrontend.ensure(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("Quellen", HaText.installed()["ui.panel.logbook.sources"])
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
        assertFalse("the new table took its place (#1960)", File(cache, "strings-v6-de-d1.json").exists())
    }

    @Test
    fun aPartialRecorderTableRetriesAndPublishesEachRecoveredPanel() {
        val client = Any()
        HaFrontend.claim(client, origin)
        val history = "$origin/static/translations/history/de-d1.json"
        val logbook = "$origin/static/translations/logbook/de-d1.json"
        val h = served.remove(history)!!
        val l = served.remove(logbook)!!
        fun read() {
            HaFrontend.ensure(client, origin, "de") {}
            assertTrue(HaFrontend.awaitIdle())
        }
        read()
        assertEquals("Abbrechen", HaText.installed()["ui.common.cancel"])
        assertNull(HaText.installed()["ui.panel.history.sources_count"])
        served[history] = h
        read()
        assertEquals("Quellen: {count}", HaText.installed()["ui.panel.history.sources_count"])
        assertFalse(File(cache, "strings-v7-de-d1.json").exists())
        served[logbook] = l
        read()
        assertEquals("Quellen", HaText.installed()["ui.panel.logbook.sources"])
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
        asked.clear()
        read()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun alternatingRecorderFailuresConvergeOnOneCompleteOfflineTable() {
        val history = "$origin/static/translations/history/de-d1.json"
        val logbook = "$origin/static/translations/logbook/de-d1.json"
        val activity = served.remove(logbook)!!
        val client = Any()
        HaFrontend.claim(client, origin)
        fun read() {
            HaFrontend.ensure(client, origin, "de") {}
            assertTrue(HaFrontend.awaitIdle())
        }
        read()
        assertEquals("Quellen: {count}", HaText.installed()["ui.panel.history.sources_count"])
        assertFalse(File(cache, "strings-v7-de-d1.json").exists())
        served.remove(history)
        served[logbook] = activity
        asked.clear()
        read()
        fun checkBoth() {
            assertEquals("Quellen: {count}", HaText.installed()["ui.panel.history.sources_count"])
            assertEquals("Quellen", HaText.installed()["ui.panel.logbook.sources"])
            assertEquals("Abbrechen", HaText.installed()["ui.common.cancel"])
        }
        checkBoth()
        assertEquals(listOf("$origin/", logbook), asked)
        asked.clear()
        read()
        assertTrue(asked.isEmpty())
        HaText.reset()
        assertTrue(HaFrontend.loadCached(origin, "de"))
        checkBoth()
    }

    @Test
    fun partialFragmentsDoNotCrossAnUpgradeOrLanguageChange() {
        served.remove("$origin/static/translations/logbook/de-d1.json")
        assertTrue(HaFrontend.load(origin, "de"))
        assertTrue(HaFrontend.load(origin, "en"))
        assertNull(HaText.installed()["ui.panel.history.sources_count"])
        assertTrue(HaFrontend.load(origin, "de"))
        served["$origin/"] = served.getValue("$origin/").replace("abc123", "abc456")
        served["$origin/frontend_latest/app.abc456.js"] = served.getValue("$origin/frontend_latest/app.abc123.js")
            .replace("d1", "d2")
        served["$origin/static/translations/de-d2.json"] = "{}"
        served["$origin/static/translations/logbook/de-d2.json"] = served.getValue("$origin/static/translations/history/de-d1.json")
            .replace("history", "logbook")
        assertTrue(HaFrontend.load(origin, "de"))
        assertNull(HaText.installed()["ui.panel.history.sources_count"])
        assertEquals("Quellen: {count}", HaText.installed()["ui.panel.logbook.sources_count"])
        assertFalse(File(cache, "strings-v4-de-d2.json").exists())
    }

    @Test
    fun anIncompleteUpgradeKeepsTheLastCompleteTableForAnOfflineRestart() {
        assertTrue(HaFrontend.load(origin, "de"))
        served["$origin/"] = served.getValue("$origin/").replace("abc123", "abc456")
        served["$origin/frontend_latest/app.abc456.js"] = served.getValue("$origin/frontend_latest/app.abc123.js")
            .replace("d1", "d2")
        for (part in listOf("", "lovelace/", "config/", "logbook/")) {
            val base = "$origin/static/translations/$part"
            served["${base}de-d2.json"] = served.getValue("${base}de-d1.json").replace("Abbrechen", "Neu")
        }
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Neu", HaText.installed()["ui.common.cancel"])
        assertNull(HaText.installed()["ui.panel.history.sources_count"])
        val history = served.getValue("$origin/static/translations/history/de-d1.json")
        fun restart() {
            HaFrontend.reset()
            HaText.reset()
            asked.clear()
            assertTrue(HaFrontend.loadCached(origin, "de"))
            assertTrue(asked.isEmpty())
        }
        restart()
        assertEquals("Abbrechen", HaText.installed()["ui.common.cancel"])
        assertEquals("Quellen: {count}", HaText.installed()["ui.panel.history.sources_count"])
        served["$origin/static/translations/history/de-d2.json"] = history
        assertTrue(HaFrontend.load(origin, "de"))
        restart()
        assertEquals("Neu", HaText.installed()["ui.common.cancel"])
    }

    @Test
    fun anUnchangedPartialTableDoesNotRedrawTheDashboard() {
        served.remove("$origin/static/translations/logbook/de-d1.json")
        val client = Any()
        HaFrontend.claim(client, origin)
        var installs = 0
        fun read() {
            HaFrontend.ensure(client, origin, "de") { installs++ }
            assertTrue(HaFrontend.awaitIdle())
        }
        read()
        val version = HaText.version
        read()
        assertEquals(2, asked.count { "/logbook/" in it })
        assertEquals(1, installs)
        assertEquals(version, HaText.version)
    }

    @Test
    fun onlyAdvertisedFragmentsAreRequestedIncludingLovelaceAndConfig() {
        val app = "$origin/frontend_latest/app.abc123.js"
        served[app] = served.getValue(app).replace(""""lovelace","config","history",""", "")
        assertTrue(HaFrontend.load(origin, "de"))
        val translations = asked.filter { "/translations/" in it }
        val base = "$origin/static/translations"
        assertEquals(listOf("$base/de-d1.json", "$base/logbook/de-d1.json"), translations)
        assertNull(HaText.installed()["ui.panel.history.sources_count"])
        assertEquals("Quellen", HaText.installed()["ui.panel.logbook.sources"])
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
    }

    @Test
    fun aLaterFragmentOverridesCoreAndEarlierFragmentsEvenAfterARetry() {
        val base = "$origin/static/translations/"
        fun label(name: String) = """{"ui":{"common":{"cancel":"$name"}}}"""
        served[base + "lovelace/de-d1.json"] = label("Lovelace")
        served.remove(base + "history/de-d1.json")
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Lovelace", HaText.installed()["ui.common.cancel"])
        served[base + "history/de-d1.json"] = label("History")
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("History", HaText.installed()["ui.common.cancel"])
        HaText.reset()
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertEquals("History", HaText.installed()["ui.common.cancel"])
    }

    @Test
    fun anUnadvertisedPanelDoesNotPreventCaching() {
        val app = "$origin/frontend_latest/app.abc123.js"
        served[app] = served.getValue(app).replace(""""logbook",""", "")
        assertTrue(HaFrontend.load(origin, "de"))
        assertFalse(asked.any { "/logbook/" in it })
        assertEquals("Quellen: {count}", HaText.installed()["ui.panel.history.sources_count"])
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
    }

    @Test
    fun offlineATableCachedBeforeTheConfigWordsStillServes() {
        assertTrue(HaFrontend.load(origin, "de"))
        // A cache from before the config words: the old table only (core and Lovelace words), and HA out of reach.
        File(cache, "strings-v7-de-d1.json").delete()
        File(cache, "strings-de-d1.json").writeText("""{"ui.common.cancel":"Alt","state.default.unavailable":"Nicht verfügbar"}""")
        HaText.reset()
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertEquals("Alt", HaText.installed()["ui.common.cancel"])
        assertNull("no config words in it: the wide History layout waits", HaText.installed()["ui.panel.config.integrations.caption"])
    }

    @Test
    fun deviceTypesComeFromTheConfigFragmentWithoutHoldingUpWideHistory() {
        assertTrue(HaFrontend.load(origin, "de"))
        val words = HaText.installed()
        assertEquals("Unbenannter {type}", words["ui.panel.config.devices.unnamed_device"])
        assertEquals("Gerät", words["ui.panel.config.devices.type.device"])
        assertEquals("Dienst", words["ui.panel.config.devices.type.service"])
        assertEquals("Unbenannter Dienst", HaText.ui("ui.panel.config.devices.unnamed_device",
            "type" to HaText.ui("ui.panel.config.devices.type.service")))
        assertEquals("Only the Sources pane's own words gate wide History",
            listOf("ui.panel.config.integrations.caption"), HaFrontend.CONFIG_KEYS)
    }

    @Test
    fun aV2TableServesOfflineThenGetsTheDeviceTypesOnTheNextRead() {
        assertTrue(HaFrontend.load(origin, "de"))
        File(cache, "strings-v7-de-d1.json").delete()
        File(cache, "strings-v2-de-d1.json").writeText("""{"ui.panel.config.integrations.caption":"Alt"}""")
        val client = Any()
        HaFrontend.claim(client, origin)
        HaFrontend.ensureCached(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("Alt", HaText.installed()["ui.panel.config.integrations.caption"])
        assertNull(HaText.installed()["ui.panel.config.devices.type.service"])
        asked.clear()
        HaFrontend.ensure(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertTrue("$origin/static/translations/config/de-d1.json" in asked)
        assertEquals("Dienst", HaText.installed()["ui.panel.config.devices.type.service"])
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
    }

    @Test
    fun ofTheConfigFragmentOnlyTheWordsVitroDrawsAreKept() {
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Integrationen", HaText.ui("ui.panel.config.integrations.caption"))
        // The rest of the config panels' words stay out of the table, and out of its cache.
        assertNull(HaText.installed()["ui.panel.config.automation.caption"])
        val kept = File(cache, "strings-v7-de-d1.json").readText()
        assertTrue(kept.contains("Integrationen"))
        assertFalse(kept.contains("Automatisierungen"))
    }

    @Test
    fun withoutItsConfigFragmentTheTableIsUsedButNotKept() {
        served.remove("$origin/static/translations/config/de-d1.json")
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Eintrag hinzufügen", HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"))
        assertNull(HaText.installed()["ui.panel.config.integrations.caption"])
        assertFalse(File(cache, "strings-v7-de-d1.json").exists())
        // A table cached before the config words (`strings-…`) isn't read: the next load asks HA.
        File(cache, "strings-de-d1.json").writeText("""{"ui.common.cancel":"Alt"}""")
        served["$origin/static/translations/config/de-d1.json"] = """{"ui":{"panel":{"config":{"integrations":{"caption":"Integrationen"}}}}}"""
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Integrationen", HaText.ui("ui.panel.config.integrations.caption"))
        assertEquals("Abbrechen", HaText.ui("ui.common.cancel"))
    }

    @After fun tearDown() {
        // Nothing queued runs on into the next test.
        HaFrontend.awaitIdle()
        HaFrontend.reset()
        HaFrontend.cacheDir = null
        HaText.reset()
        cache.deleteRecursively()
    }


    @Test
    fun theStringsAreHasOwnFilesForTheUsersLanguage() {
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        assertEquals("Eintrag hinzufügen", HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"))
        assertEquals("Abbrechen", HaText.ui("ui.common.cancel"))
        assertEquals(setOf("en", "de", "pt-BR"), HaFrontend.languages.toSet())
    }

    @Test
    fun directionUsesTheServersTranslationMetadataEvenOffline() {
        // A synthetic flag distinguishes the server's metadata from the bundled fallback.
        val bundle = "$origin/frontend_latest/app.abc123.js"
        served[bundle] = served.getValue(bundle).replace(""""de":{""", """"de":{"isRTL":true,""")
        assertTrue(HaFrontend.load(origin, "de"))
        assertTrue(WebIslandPage.languageMeta("de").getBoolean("isRTL"))
        assertFalse(WebIslandPage.languageMeta("ar").getBoolean("isRTL"))
        HaFrontend.reset()
        assertFalse(WebIslandPage.languageMeta("de").getBoolean("isRTL"))
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertTrue(WebIslandPage.languageMeta("de").getBoolean("isRTL"))
    }

    @Test
    fun aLanguageTheFrontendLacksIsEnglish() {
        assertTrue(HaFrontend.load(origin, "xx"))
        assertEquals("Unavailable", HaText.ui("state.default.unavailable"))
        assertTrue("$origin/static/translations/en-e1.json" in asked)
    }

    @Test
    fun theCacheIsPerFrontendVersionAndLanguageAndServesAnHaThatCantBeReached() {
        assertTrue(HaFrontend.load(origin, "de"))
        assertTrue(File(cache, "meta-abc123.json").isFile)
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
        // The same frontend again: only its index is fetched, the rest is the cache's.
        asked.clear()
        HaText.reset()
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals(listOf("$origin/"), asked)
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        // HA can't be reached: the last frontend it served, from the cache.
        HaFrontend.fetch = { null }
        HaText.reset()
        assertFalse(HaFrontend.load(origin, "de"))
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        // Another HA has no cache of its own.
        assertFalse(HaFrontend.loadCached("http://192.0.2.20:8123", "de"))
    }

    @Test
    fun beforeHaHasEverBeenReadOnlyTheBuiltInWordsAreThere() {
        HaFrontend.fetch = { null }
        assertFalse(HaFrontend.load(origin, "de"))
        assertEquals("Unavailable", HaText.ui("state.default.unavailable"))
        assertEquals("Unknown", HaText.ui("state.default.unknown"))
    }

    @Test
    fun withoutItsLovelaceFragmentTheTableIsUsedButNotKept() {
        served.remove("$origin/static/translations/lovelace/de-d1.json")
        assertTrue(HaFrontend.load(origin, "de"))
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        assertFalse(File(cache, "strings-v7-de-d1.json").exists())
        // The next load retries Lovelace and keeps the complete table.
        served["$origin/static/translations/lovelace/de-d1.json"] = """{"ui":{"panel":{"lovelace":{"cards":{"todo-list":{"add_item":"Eintrag hinzufügen"}}}}}}"""
        asked.clear()
        assertTrue(HaFrontend.load(origin, "de"))
        assertTrue("$origin/static/translations/lovelace/de-d1.json" in asked)
        assertTrue(File(cache, "strings-v7-de-d1.json").isFile)
        assertEquals("Eintrag hinzufügen", HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"))
    }

    @Test
    fun ensureRetriesAMissingConfigFragmentWithoutRestarting() {
        val client = Any()
        HaFrontend.claim(client, origin)
        val config = "$origin/static/translations/config/de-d1.json"
        val words = served.remove(config)!!
        HaFrontend.ensure(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("Abbrechen", HaText.installed()["ui.common.cancel"])
        assertNull(HaText.installed()["ui.panel.config.devices.type.service"])

        served[config] = words
        asked.clear()
        HaFrontend.ensure(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertTrue("the next ensure retries config", config in asked)
        assertEquals("Dienst", HaText.installed()["ui.panel.config.devices.type.service"])
        asked.clear()
        HaFrontend.ensure(client, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertTrue("a complete table is reused", asked.isEmpty())
    }

    @Test
    fun ensureAsksAgainForALanguageWhoseLovelaceFragmentDidntCome() {
        val client = Any()
        HaFrontend.claim(client, origin)
        served.remove("$origin/static/translations/lovelace/de-d1.json")
        val first = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de") { first.countDown() }
        assertTrue(first.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        // The fragment is back: the same ensure (no reconnect) asks again and gets the whole table.
        served["$origin/static/translations/lovelace/de-d1.json"] = """{"ui":{"panel":{"lovelace":{"cards":{"todo-list":{"add_item":"Eintrag hinzufügen"}}}}}}"""
        val second = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de") { second.countDown() }
        assertTrue(second.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("Eintrag hinzufügen", HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"))
        // Whole now: asking once more fetches nothing.
        asked.clear()
        HaFrontend.ensure(client, origin, "de") {}
        Thread.sleep(200)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aRetiredClientsLateDownloadLeavesTheStringsAlone() {
        val retired = Any()
        val current = Any()
        val release = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        HaFrontend.fetch = { url -> release.await(); asked += url; served[url]?.toByteArray() }
        HaFrontend.claim(retired, origin)
        HaFrontend.ensure(retired, origin, "de") { done.countDown() }
        // A new client takes over while the old one's download is still on its way.
        HaFrontend.claim(current, origin)
        release.countDown()
        HaFrontend.ensure(current, origin, "xx") {}
        assertFalse("the retired client's strings are never installed", done.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(null, HaText.language.takeIf { it == "de" })
        // A client that isn't the owner can't start a download at all.
        val stranger = Any()
        asked.clear()
        HaFrontend.ensure(stranger, origin, "de") { done.countDown() }
        Thread.sleep(200)
        assertTrue(asked.none { it.endsWith("de-d1.json") })
    }

    @Test
    fun aReadQueuedForAClientThatWasReplacedFetchesNothing() {
        // A slow or unreachable Home Assistant: a reconnect's read queues behind one still waiting for HA. When another
        // client takes over meanwhile, the queued read fetches nothing, so it can't hold the new client's reads up.
        val old = Any()
        val gate = java.util.concurrent.CountDownLatch(1)
        val indexReads = java.util.concurrent.atomic.AtomicInteger(0)
        HaFrontend.fetch = { url ->
            if (url == "$origin/") { indexReads.incrementAndGet(); gate.await() }
            served[url]?.toByteArray()
        }
        HaFrontend.claim(old, origin)
        HaFrontend.ensure(old, origin, "de") {}
        awaitCondition("the first read waits for HA") { indexReads.get() == 1 }
        HaFrontend.ensure(old, origin, "de", revalidate = true) {}
        HaFrontend.claim(Any(), origin)
        gate.countDown()
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("the replaced client's queued read never asked HA", 1, indexReads.get())
    }

    @Test
    fun reconnectsDuringASlowReadKeepJustTheNewestFollowUpInItsPlaceInLine() {
        val client = Any()
        val epochs = mutableListOf<Long>()
        val installs = mutableListOf<Long>()
        val ready = mutableListOf<Long>()
        HaFrontend.claim(client, origin) { _, epoch -> epochs += epoch }
        val started = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        var reads = 0
        HaFrontend.fetch = { url ->
            if (url == "$origin/" && ++reads == 1) {
                started.countDown()
                await(resume)
                null
            } else served[url]?.toByteArray()
        }
        fun refresh(epoch: Long) = HaFrontend.ensure(client, origin, "de", revalidate = true, readEpoch = epoch) {
            installs += epoch
        }
        try {
            refresh(1)
            await(started)
            refresh(2)
            HaFrontend.ensure(client, origin, "de", revalidate = true, readEpoch = 2, settled = { if (it) ready.addAll(installs) }) { installs += 2 }
            for (epoch in 3L..33L) refresh(epoch)
            refresh(32) // A late request from an older connection must not replace the newest callback.
        } finally {
            resume.countDown()
        }
        assertTrue(HaFrontend.awaitIdle())
        assertEquals(2, reads)
        assertEquals(listOf(1L, 33L), epochs)
        assertEquals(listOf(33L), installs)
        assertEquals(installs, ready)
    }

    @Test
    fun anOlderReadEndingFirstLeavesTheNewerOneWanted() {
        // D22: two reconnects in a row queue two reads of the same strings. The first one ending must not mark them as
        // no longer on their way while the second is still queued, or the next ensure queues a third.
        val client = Any()
        HaFrontend.claim(client, origin)
        // Without the Lovelace fragment nothing counts as installed, so only `wanted` stops a duplicate.
        served.remove("$origin/static/translations/lovelace/de-d1.json")
        val indexReads = java.util.concurrent.atomic.AtomicInteger(0)
        val gates = List(3) { java.util.concurrent.CountDownLatch(1) }
        HaFrontend.fetch = { url ->
            if (url == "$origin/") gates.getOrNull(indexReads.getAndIncrement())?.await(5, java.util.concurrent.TimeUnit.SECONDS)
            served[url]?.toByteArray()
        }
        HaFrontend.ensure(client, origin, "de", revalidate = true) {}
        awaitCondition("the first read") { indexReads.get() == 1 }
        HaFrontend.ensure(client, origin, "de", revalidate = true) {}
        gates[0].countDown()
        // The second read has started: the first one is over, its end included.
        awaitCondition("the second read") { indexReads.get() == 2 }
        HaFrontend.ensure(client, origin, "de") {}
        gates[1].countDown()
        gates[2].countDown()
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("no third read while the second was on its way", 2, indexReads.get())
    }

    private fun await(latch: java.util.concurrent.CountDownLatch) =
        assertTrue("in time", latch.await(5, java.util.concurrent.TimeUnit.SECONDS))

    @Test
    fun aLanguageTheUserHasLeftIsNotInstalled() {
        val client = Any()
        HaFrontend.claim(client, origin)
        val german = java.util.concurrent.CountDownLatch(1)
        val gate = java.util.concurrent.CountDownLatch(1)
        HaFrontend.fetch = { url -> if (url.endsWith("de-d1.json")) gate.await(); served[url]?.toByteArray() }
        HaFrontend.ensure(client, origin, "de") { german.countDown() }
        // French is picked while German is still coming (this frontend has no French: English serves it).
        val french = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "fr") { french.countDown() }
        gate.countDown()
        assertFalse(german.await(1, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(HaText.ui("state.default.unavailable") == "Nicht verfügbar")
    }

    @Test
    fun aReconnectReadsHasIndexAgainAndFindsAnUpgradedFrontend() {
        val client = Any()
        HaFrontend.claim(client, origin)
        val first = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de") { first.countDown() }
        await(first)
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        // HA is upgraded: a new app bundle and a new German file.
        served["$origin/"] = """<script type="module" src="/frontend_latest/app.def456.js"></script>"""
        served["$origin/frontend_latest/app.def456.js"] = """JSON.parse('{"fragments":[],"translations":{"en":{"nativeName":"English","hash":"e2"},"de":{"nativeName":"Deutsch","hash":"d2"}}}')"""
        served["$origin/static/translations/de-d2.json"] = """{"state":{"default":{"unavailable":"Nicht erreichbar"}}}"""
        served["$origin/static/translations/lovelace/de-d2.json"] = "{}"
        // The same request again changes nothing; a reconnect's revalidation does.
        HaFrontend.ensure(client, origin, "de") {}
        val second = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de", revalidate = true) { second.countDown() }
        await(second)
        assertEquals("Nicht erreichbar", HaText.ui("state.default.unavailable"))
    }

    @Test
    fun aReconnectToAnUnchangedFrontendInstallsNothingAndTellsNobody() {
        // A start installs the cached strings, then HA's own a moment later; every reconnect reads HA's again. The same
        // files each time are no change: HaText's version stays, so the dashboard isn't built again (A §3, G L1).
        val client = Any()
        HaFrontend.claim(client, origin)
        val first = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de", revalidate = true) { first.countDown() }
        await(first)
        val version = HaText.version
        // The next start of the same HA: the cache first, then HA itself, then two reconnects.
        val next = Any()
        HaFrontend.claim(next, origin)
        val told = java.util.concurrent.atomic.AtomicInteger(0)
        HaFrontend.ensureCached(next, origin, "de") { told.incrementAndGet() }
        asked.clear()
        assertTrue(HaFrontend.awaitIdle())
        repeat(3) { n ->
            HaFrontend.ensure(next, origin, "de", revalidate = true) { told.incrementAndGet() }
            // Each reconnect's work done, the install (or not) included, before anything is read.
            assertTrue(HaFrontend.awaitIdle())
            assertEquals("HA's index read again", n + 1, asked.count { it == "$origin/" })
        }
        assertEquals("nobody is told of unchanged strings", 0, told.get())
        assertEquals("HaText keeps its version", version, HaText.version)
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
    }

    @Test
    fun anUpgradedFrontendStillInstallsAfterAnUnchangedReconnect() {
        val client = Any()
        HaFrontend.claim(client, origin)
        val first = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de", revalidate = true) { first.countDown() }
        await(first)
        served["$origin/static/translations/de-d2.json"] = """{"state":{"default":{"unavailable":"Nicht erreichbar"}}}"""
        served["$origin/static/translations/lovelace/de-d2.json"] = "{}"
        served["$origin/"] = """<script type="module" src="/frontend_latest/app.def456.js"></script>"""
        served["$origin/frontend_latest/app.def456.js"] = """JSON.parse('{"fragments":[],"translations":{"en":{"nativeName":"English","hash":"e2"},"de":{"nativeName":"Deutsch","hash":"d2"}}}')"""
        val second = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de", revalidate = true) { second.countDown() }
        await(second)
        assertEquals("Nicht erreichbar", HaText.ui("state.default.unavailable"))
        // Strings someone else put in HaText (a test's, a reset) since: the same files go in again.
        HaText.reset()
        val third = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(client, origin, "de", revalidate = true) { third.countDown() }
        await(third)
        assertEquals("Nicht erreichbar", HaText.ui("state.default.unavailable"))
    }

    @Test
    fun anotherHasStringsAreDroppedWhenANewClientClaims() {
        val first = Any()
        HaFrontend.claim(first, origin)
        val done = java.util.concurrent.CountDownLatch(1)
        HaFrontend.ensure(first, origin, "de") { done.countDown() }
        await(done)
        assertEquals("de", HaText.language)
        // The same HA again keeps them until its own arrive; another HA starts from the built-in words.
        HaFrontend.claim(Any(), origin)
        assertEquals("de", HaText.language)
        HaFrontend.claim(Any(), "http://192.0.2.20:8123")
        assertEquals(null, HaText.language)
    }

    @Test
    fun aClaimCantComeBetweenAnInstallsCheckAndItsStrings() {
        val old = Any()
        HaFrontend.claim(old, origin)
        val inside = java.util.concurrent.CountDownLatch(1)
        val claimed = java.util.concurrent.atomic.AtomicBoolean(false)
        var claimer: Thread? = null
        HaFrontend.beforeInstall = {
            // A new client claims while the old one's install is between its check and its strings.
            claimer = Thread { HaFrontend.claim(Any(), origin); claimed.set(true) }.apply { start() }
            Thread.sleep(200)
            assertFalse("the claim waits for the install", claimed.get())
            inside.countDown()
        }
        try {
            val done = java.util.concurrent.CountDownLatch(1)
            HaFrontend.ensure(old, origin, "de") { done.countDown() }
            await(done)
            await(inside)
            claimer!!.join(5_000)
            assertTrue(claimed.get())
        } finally {
            HaFrontend.beforeInstall = null
        }
    }

    @Test
    fun resetKeepsTheNextClientsMetadataWhenItInstallsAsSoonAsTheLockIsFree() {
        val next = Any()
        HaFrontend.afterResetUnlock = {
            HaFrontend.claim(next, origin)
            HaFrontend.ensure(next, origin, "de") {}
            assertTrue(HaFrontend.awaitIdle())
            assertTrue("de" in HaFrontend.languages)
        }
        try {
            HaFrontend.reset()
        } finally {
            HaFrontend.afterResetUnlock = null
        }
        // The strings are marked installed, so another ensure won't fetch the metadata again.
        HaFrontend.ensure(next, origin, "de") {}
        assertTrue(HaFrontend.awaitIdle())
        assertEquals("de", HaText.language)
        assertTrue("de" in HaFrontend.languages)
        assertFalse("the new metadata supersedes the pinned fallback", HaFrontend.isRtl("ar"))
    }

    @Test
    fun theMetadataIsReadOutOfTheAppBundle() {
        val m = HaFrontend.metadataOf("""x=JSON.parse('{"fragments":[],"translations":{"fr":{"nativeName":"Français","hash":"f1"},"it":{"nativeName":"L\'italiano","hash":"i1"}}}');""")!!
        assertEquals("f1", m.getJSONObject("translations").getJSONObject("fr").getString("hash"))
        assertEquals("L'italiano", m.getJSONObject("translations").getJSONObject("it").getString("nativeName"))
        assertEquals(null, HaFrontend.metadataOf("no metadata here"))
    }

    @Test
    fun cachePrunesOldVersionsWhileNeverDeletingRunningVersion() {
        for (i in 1..10) {
            val meta = File(cache, "meta-old$i.json").apply { writeText("""{"fragments":[],"translations":{}}""") }
            val strings = File(cache, "strings-v7-de-old$i.json").apply { writeText("""{"k":"$i"}""") }
            meta.setLastModified(1_000L * i)
            strings.setLastModified(1_000L * i)
        }
        HaFrontend.maxCacheFiles = 4
        assertTrue(HaFrontend.load(origin, "de"))

        val kept = cache.listFiles().orEmpty().map { it.name }.toSet()
        assertTrue("bounded by maxCacheFiles: $kept", kept.size <= 4)
        assertTrue("active meta kept: $kept", "meta-abc123.json" in kept)
        assertTrue("active strings kept: $kept", "strings-v7-de-d1.json" in kept)
        assertTrue("active current pointer kept: $kept", kept.any { it.startsWith("current-") })

        // Even when the byte limit is smaller than the running version's files, the running version is never deleted.
        File(cache, "meta-stale.json").apply { writeText("{}"); setLastModified(500L) }
        HaFrontend.maxCacheBytes = 10L
        assertTrue(HaFrontend.load(origin, "de"))
        val afterTight = cache.listFiles().orEmpty().map { it.name }.toSet()
        assertFalse("stale file deleted: $afterTight", "meta-stale.json" in afterTight)
        assertTrue("active meta never deleted", "meta-abc123.json" in afterTight)
        assertTrue("active strings never deleted", "strings-v7-de-d1.json" in afterTight)
        assertTrue("offline load still works", HaFrontend.loadCached(origin, "de"))
    }

    /** No room for the new words on the disk: they show, and a start offline still has the last ones that are on it. */
    @Test
    fun wordsThatCouldntBeWrittenDontTakeTheLastOnesPlaceOffline() {
        assertTrue(HaFrontend.load(origin, "de"))
        served["$origin/"] = served.getValue("$origin/").replace("abc123", "bcd234")
        served["$origin/frontend_latest/app.bcd234.js"] = served.getValue("$origin/frontend_latest/app.abc123.js").replace("\"d1\"", "\"d2\"")
        listOf("", "lovelace/", "history/", "logbook/", "map/").forEach {
            served["$origin/static/translations/${it}de-d2.json"] = served.getValue("$origin/static/translations/${it}de-d1.json").replace("Abbrechen", "Zurück")
        }
        HaFrontend.maxCacheFiles = 1
        for (blocked in listOf("strings-v7-de-d2.json.tmp", "meta-bcd234.json.tmp")) {
            File(cache, "meta-bcd234.json").delete()
            File(cache, "strings-v7-de-d2.json").delete()
            val block = File(cache, blocked).apply { mkdir() }
            assertTrue(HaFrontend.load(origin, "de"))
            assertEquals("Zurück", HaText.ui("ui.common.cancel"))
            assertTrue("$blocked: ${cache.list()?.toList()}", HaFrontend.loadCached(origin, "de"))
            assertEquals(blocked, "Abbrechen", HaText.ui("ui.common.cancel"))
            block.delete()
        }
        assertTrue(HaFrontend.load(origin, "de"))
        assertTrue(HaFrontend.loadCached(origin, "de"))
        assertEquals("written at last", "Zurück", HaText.ui("ui.common.cancel"))
    }

    /** Another person's language, read before, and one that an older app of ours read and nobody has asked for since. */
    @Test
    fun theRunningVersionsOtherLanguagesStayThereForAStartOffline() {
        assertTrue(HaFrontend.load(origin, "de"))
        File(cache, "strings-v7-en-e1.json").writeText("""{"ui.common.cancel":"Cancel"}""")
        File(cache, "strings-v6-pt-BR-p1.json").writeText("""{"ui.common.cancel":"Cancelar"}""")
        File(cache, "strings-v6-fr-f0.json").writeText("""{"ui.common.cancel":"Annuler"}""") // no language of this version
        cache.listFiles()!!.forEach { it.setLastModified(1_000L) }
        HaFrontend.maxCacheFiles = 1
        assertTrue(HaFrontend.load(origin, "de"))
        assertFalse(File(cache, "strings-v6-fr-f0.json").exists())
        for ((language, cancel) in listOf("en" to "Cancel", "pt-BR" to "Cancelar", "de" to "Abbrechen")) {
            assertTrue(language, HaFrontend.loadCached(origin, language))
            assertEquals(cancel, HaText.ui("ui.common.cancel"))
        }
    }
}
