/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceResource
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The language of a start, on a device whose own is English: the words of the user's profile are there before the first paint
 * whenever the cache has them, and stay after it.
 */
class StartLanguageTest {
    private val origin = FakeHaServer.BASE
    private val server = FakeHaServer()
    private val served = HashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()
    private val waiting = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    private val resources = CopyOnWriteArrayList<List<String>>()
    private val device = HaLocale.deviceLocale
    private val fetch = HaFrontend.fetch
    private var client: HaDashboardClient? = null
    private lateinit var cache: File

    @Before fun setUp() {
        HaLocale.deviceLocale = { Locale.US }
        cache = Files.createTempDirectory("start-language").toFile()
        HaFrontend.cacheDir = cache
        HaFrontend.fetch = { url -> asked += url.removePrefix(origin); served[url]?.toByteArray() }
        serve("abc123")
    }

    /** Home Assistant's frontend, as build [app]: three languages and two parts, `lovelace` for dashboards and `config`. */
    private fun serve(app: String, cancel: Map<String, String> = mapOf("en" to "Cancel", "de" to "Abbrechen", "fr" to "Annuler")) {
        served["$origin/"] = """<html><script type="module" crossorigin src="/frontend_latest/core.c0ffee.js"></script><script type="module" crossorigin src="/frontend_latest/app.$app.js"></script></html>"""
        val languages = cancel.keys.joinToString(",") { """"$it":{"nativeName":"$it","hash":"$app"}""" }
        served["$origin/frontend_latest/app.$app.js"] = """const r=JSON.parse('{"fragments":["lovelace","config"],"translations":{$languages}}');"""
        for ((language, word) in cancel) {
            served["$origin/static/translations/$language-$app.json"] = """{"ui":{"common":{"cancel":"$word"}}}"""
            served["$origin/static/translations/lovelace/$language-$app.json"] = """{"ui":{"panel":{"lovelace":{"cards":{"todo-list":{"add_item":"+ $word"}}}}}}"""
            served["$origin/static/translations/config/$language-$app.json"] = """{"ui":{"panel":{"config":{"integrations":{"caption":"Integrations"}}}}}"""
        }
    }

    @After fun tearDown() {
        client?.close()
        HaFrontend.awaitIdle()
        HaFrontend.reset()
        HaFrontend.cacheDir = null
        HaFrontend.fetch = fetch
        HaText.reset()
        HaLocale.deviceLocale = device
        HaLocale.reset()
        server.shutdown()
        cache.deleteRecursively()
    }

    private fun idle() = repeat(3) { assertTrue(HaFrontend.awaitIdle()) } // a read can ask for another
    private fun words() = HaText.ui("ui.common.cancel")
    private val starts get() = server.commands("lovelace/config").size

    /** The app starts anew and connects; the user's profile says [language]. Up to just before the first paint. */
    private fun start(language: String): HaDashboardClient {
        client?.close()
        idle()
        HaFrontend.reset()
        HaText.reset()
        asked.clear()
        waiting.clear()
        val before = starts
        val c = HaDashboardClient(
            haBase = origin, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, store = EntityStore(),
            connect = { url -> Profile(server.connect(url), server.sockets.last(), language) },
            listener = object : HaDashboardClient.Listener {
                override fun onResources(resources: List<LovelaceResource>) { this@StartLanguageTest.resources += resources.map { it.url } }
            }, scheduler = { ms, run -> waiting += ms to run; true }, deferUntilFirstPaint = true,
        ).also { client = it }
        c.start("wall-test")
        awaitCondition("connected") { starts > before }
        awaitCondition("profile") { HaLocale.current.language == language }
        idle()
        return c
    }

    private fun paint(c: HaDashboardClient) {
        c.onFirstPaint()
        idle()
    }

    @Test fun theProfilesWordsAreThereBeforeTheFirstPaintAndStay() {
        paint(start("de"))
        assertEquals("Abbrechen", words())
        val c = start("de")
        assertEquals("before the first paint", "Abbrechen", words())
        assertEquals("from the cache alone", emptyList<String>(), asked.toList())
        paint(c)
        assertEquals("Abbrechen", words())
        assertEquals("the same release: nothing is read yet", emptyList<String>(), asked.toList())
        waiting.single { it.first == 60_000L }.second()
        awaitCondition("looked at a minute later") { "/" in asked }
        idle()
        assertEquals("Abbrechen", words())
    }

    /** Home Assistant may have been restarted meanwhile, with other integrations: as its own page does, a new connection reads them anew. */
    @Test fun aReconnectLooksRightAway() {
        paint(start("de"))
        paint(start("de"))
        serve("def456", mapOf("en" to "Cancel", "de" to "Verwerfen"))
        server.dropConnection()
        awaitCondition("its new words") { words() == "Verwerfen" }
    }

    /** A dev or nightly Home Assistant changes its frontend under one version. */
    @Test fun anotherFrontendUnderTheSameReleaseComesAMinuteLater() {
        paint(start("de"))
        serve("def456", mapOf("en" to "Cancel", "de" to "Verwerfen"))
        paint(start("de"))
        assertEquals("Abbrechen", words())
        waiting.single { it.first == 60_000L }.second()
        awaitCondition("its new words") { words() == "Verwerfen" }
    }

    /** A sign-out takes the warm start's list of them, and the words stay: who signs in again has both at once, with nothing read. */
    @Test fun theStartPagesModulesComeBackWithTheWords() {
        served["$origin/"] += """<script type="module">import("/hacsfiles/acme/acme.js");</script>"""
        paint(start("de"))
        assertTrue("$asked", "/" in asked)
        resources.clear()
        paint(start("de"))
        assertEquals("nothing is read", emptyList<String>(), asked.toList())
        awaitCondition("its modules: $resources") { resources.any { "/hacsfiles/acme/acme.js" in it } }
    }

    /** Only the very same release fits. One that isn't known, here or in the cache, doesn't. */
    @Test fun theCacheFitsOnlyItsOwnRelease() {
        server.haVersion = "2026.12.1"
        paint(start("de"))
        fun fits(release: String?) = HaFrontend.cachedMatchesVersion(origin, "de", release)
        assertTrue(fits("2026.12.1"))
        for (other in listOf("2026.12.0", "2026.12.2", "2027.1.0", "", null)) assertFalse("$other", fits(other))
        val current = cache.listFiles().orEmpty().single { it.name.startsWith("current-") }
        val kept = JSONObject(current.readText())
        kept.remove("ha_version")
        for (text in listOf(kept.toString(), "{", "")) {
            current.writeText(text)
            assertFalse(text, fits("2026.12.1") || fits("") || fits(null))
        }
    }

    @Test fun anUpdatedHomeAssistantsWordsFollowThePaint() {
        paint(start("de"))
        server.haVersion = "2027.1.0"
        serve("def456", mapOf("en" to "Cancel", "de" to "Verwerfen"))
        val c = start("de")
        assertEquals("the last ones until then", "Abbrechen", words())
        assertEquals(emptyList<String>(), asked.toList())
        paint(c)
        assertEquals("Verwerfen", words())
    }

    /** Changed in the profile while this panel was off: the cache has none of it. Only the first screen's words are worth the link. */
    @Test fun aLanguageChangedWhileThePanelWasOffline() {
        paint(start("de"))
        val c = start("fr")
        assertEquals("Annuler", words())
        assertTrue("$asked", asked.any { "/lovelace/fr-" in it } && asked.none { "/config/" in it })
        paint(c)
        assertEquals("Annuler", words())
        assertTrue("the rest after it: $asked", asked.any { "/config/fr-" in it })
        assertEquals("nothing twice", asked.filter { it.endsWith(".json") }.distinct(), asked.filter { it.endsWith(".json") })
        start("fr")
        assertEquals("and kept", "Annuler" to emptyList<String>(), words() to asked.toList())
    }

    @Test fun englishAsksForNothingBeforeTheFirstPaint() {
        val c = start("en")
        assertEquals(emptyList<String>(), asked.toList())
        paint(c)
        assertEquals("Cancel", words())
        assertTrue("/" in asked)
    }

    /** Home Assistant's answers about the signed-in user, ahead of [FakeHaServer]'s, which knows no profile. */
    private class Profile(private val inner: HaSocket, private val socket: FakeHaServer.Socket, private val language: String) : HaSocket {
        override fun send(text: String) {
            val msg = JSONObject(text)
            if (msg.optString("type") == "frontend/subscribe_user_data") {
                val id = msg.getInt("id")
                socket.push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", JSONObject.NULL))
                if (msg.optString("key") == "language") {
                    socket.push(JSONObject().put("id", id).put("type", "event").put("event", JSONObject().put("value", JSONObject().put("language", language))))
                }
            }
            inner.send(text)
        }

        override fun receive(): String? = inner.receive()
        override fun close() = inner.close()
        override val isClosed get() = inner.isClosed
    }
}
