/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The warm start's disk cache ([WarmDashboardCache]): what it keeps, under which key, and what it never keeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WarmDashboardCacheTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val dir = File(app.cacheDir, HaPageData.WARM_CACHE)
    private var now = 1_000_000L

    @After
    fun reopen() {
        HaPageStorage.closed = false // a reset's clear() closes it until the process ends: the next test starts open
    }

    /** A cache that does its file work on the caller's thread, with a clock that moves 10 s per stamp. */
    private fun cache() = WarmDashboardCache(dir, io = { it.run() }, clock = { now += 10_000; now })

    private val origin = FakeHaServer.BASE
    private val key = WarmDashboardCache.Key.of(origin, "signin-a")!!

    private val themes = ThemeCatalog.parse(
        JSONObject(
            """{"default_theme": "glass", "default_dark_theme": "glass_night", "themes": {
                 "glass": {"primary-color": "#ff5722", "card-mod-theme": "glass", "ha-card-border-radius": 12,
                           "modes": {"light": {"primary-background-color": "#fafafa"}, "dark": {"primary-background-color": "#0a0a14"}}},
                 "plain": {"primary-color": "#123456", "modes":{"light":{}, "dark":{}}}}}""",
        ),
        "2026.12.1",
    )
    private val resources = LovelaceResourceList(
        listOf(LovelaceResource("/hacsfiles/bubble-card/bubble-card.js", "module"), LovelaceResource("/local/fonts.css", "css")),
        bubbleModules = true,
    )

    private fun load(c: WarmDashboardCache, k: WarmDashboardCache.Key = key, path: String? = "wall-test"): WarmDashboardCache.Bundle {
        var got: WarmDashboardCache.Bundle? = null
        c.load(k, path) { got = it }
        return got!!
    }

    private fun files() = dir.listFiles().orEmpty().filter { it.isFile }

    @Test fun aRootRecordCannotPointBackToTheRoot() {
        val c = cache()
        c.putRoot(key, origin, "wall-test")
        val file = files().single { it.name.startsWith("r-") }
        for (path in listOf("/", "///")) {
            file.writeText(path)
            assertNull(c.root(origin))
            file.writeText("wall-test")
            c.putRoot(key, origin, path)
            assertEquals("wall-test", c.root(origin))
        }
    }

    @Test fun homeIsPrivateToTheLiveSignInServerRoleUserAndRelease() {
        val c = cache()
        val scope = key.home("reader", true, false, "2026.11.2")!!
        val config = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"overview","cards":[{"type":"tile","entity":"light.study"}]}]}"""))
        c.putHome(scope, config)
        fun read(k: WarmDashboardCache.Key): String? {
            var text: String? = null
            c.loadHome(k) { text = it?.source }
            return text
        }
        assertEquals(config.source, read(scope))
        assertNull(load(c, key, "home").config)
        assertNull(read(WarmDashboardCache.Key.of("http://192.0.2.11:8123", "signin-a")!!.home("reader", true, false, "2026.11.2")!!))
        assertNull(read(WarmDashboardCache.Key.of(origin, "signin-b")!!.home("reader", true, false, "2026.11.2")!!))
        assertNull(read(key.home("guest", true, false, "2026.11.2")!!))
        assertNull(read(key.home("reader", false, false, "2026.11.2")!!))
        assertNull(read(key.home("reader", true, true, "2026.11.2")!!))
        assertNull(read(key.home("reader", true, false, "2026.11.3")!!))
        assertNull(key.home("", true, false, "2026.11.2"))
        assertNull(key.home("reader", true, false, ""))
        assertTrue(HaPageData.forgetWarmStart(app.cacheDir))
        c.putHome(scope, config)
        assertTrue(files().isEmpty())
        assertNull(key.home("reader", true, false, "2026.11.2"))
    }

    @Test fun homeNeverSavesAStartingRecoveryOrUnexpandedOverview() {
        val c = cache()
        val scope = key.home("reader", false, false, "2026.11.2")!!
        for (view in listOf(
            """{"type":"sections","sections":[{"cards":[{"type":"starting"}]}]}""",
            """{"type":"sections","sections":[{"cards":[{"type":"recovery-mode"}]}]}""",
            """{"path":"overview","strategy":{"type":"home-overview","favorite_entities":["person.reader"]}}""",
        )) {
            c.putHome(scope, LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")))
            assertTrue(files().isEmpty())
        }
    }

    @Test fun savedHomeDoesNotKeepUnexpectedSecurityData() {
        val c = cache()
        val scope = key.home("reader", false, false, "2026.11.2")!!
        val alert = JSONObject("""{"entity":"binary_sensor.front_door","severity":"alert"}""")
        fun save() {
            val card = """{"type":"home-summary","summary":"alerts","alert_entities":[$alert]}"""
            val raw = JSONObject("""{"views":[{"path":"overview","sidebar":{"sections":[{"cards":[$card]}]}}]}""")
            c.putHome(scope, LovelaceParser.parseDashboard(raw))
        }
        save()
        assertTrue(files().single().readText().contains("binary_sensor.front_door"))
        alert.put("extra", "private-input")
        save()
        assertTrue(files().isEmpty())
    }

    @Test
    fun aPreProfileCacheKeepsItsThemeNameAndDarkSetting() {
        dir.mkdirs()
        File(dir, "s-${key.digest}.json").writeText(
            """{"v":1,"key":"${key.digest}","user_theme":{"name":"glass","dark":false}}""",
        )
        assertEquals(ProfileTheme("glass", false), load(cache()).userTheme)
    }

    @Test
    fun whatItKeepsReadsBackAsHomeAssistantSentIt() {
        val c = cache()
        c.putThemes(key, themes)
        c.putUserTheme(key, ProfileTheme("glass", true, "#112233", "#ffee55"))
        c.putResources(key, resources)
        val live = LovelaceParser.parseDashboard(JSONObject(FakeHaServer.DASHBOARD_JSON))
        c.putDashboard(key, "wall-test", live.sentText!!)

        // A new process reads the same files.
        val b = load(cache())
        assertEquals("the catalog parses back equal (a live answer of the same is no change)", themes, b.themes)
        assertEquals("2026.12.1", b.themes!!.haVersion)
        assertEquals(ProfileTheme("glass", true, "#112233", "#ffee55"), b.userTheme)
        assertEquals(resources, b.resources)
        assertTrue("whether Bubble Card modules apply is kept", b.resources!!.bubbleModules)
        assertEquals("the config's source is the live one's: the engine's compare finds no change", live.source, b.config!!.source)
        assertEquals(live.views.map { it.title }, b.config!!.views.map { it.title })
    }

    @Test
    fun aDashboardWithButtonCardTemplatesKeepsTheTextHomeAssistantSent() {
        val raw = JSONObject(
            """{"button_card_templates": {"big": {"size": "60%"}},
                "views": [{"title": "Home", "cards": [{"type": "custom:button-card", "template": "big", "entity": "light.lounge_lamp"}]}]}""",
        )
        val live = LovelaceParser.parseDashboard(raw)
        assertNotNull("the merged source differs from what HA sent", live.asSent)
        val c = cache()
        c.putDashboard(key, null, live.sentText!!)
        assertEquals("merged once, as the live config is", live.source, load(cache(), path = null).config!!.source)
    }

    @Test
    fun keysKeepOriginsSignInsAndDashboardsApart() {
        val c = cache()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)

        assertNull("no sign-in, nothing kept", WarmDashboardCache.Key.of(origin, null))
        assertNull(WarmDashboardCache.Key.of(origin, ""))
        assertEquals("a trailing slash is the same origin", key, WarmDashboardCache.Key.of("$origin/", "signin-a"))

        val otherUser = WarmDashboardCache.Key.of(origin, "signin-b")!!
        val otherServer = WarmDashboardCache.Key.of("http://192.0.2.11:8123", "signin-a")!!
        assertTrue("another sign-in reads nothing of this one's", load(c, otherUser).isEmpty)
        assertTrue("another Home Assistant reads nothing", load(c, otherServer).isEmpty)
        val otherDashboard = load(c, key, "admin-only")
        assertNull("another dashboard has no config", otherDashboard.config)
        assertNotNull("but the server's themes are there", otherDashboard.themes)
        assertNull("nor does the default dashboard", load(c, key, null).config)
        assertNotNull(load(c, key, "wall-test").config)

        // The file names say neither the origin, the sign-in nor the path.
        val names = files().joinToString { it.name }
        listOf("192.0.2.10", "signin-a", "wall-test").forEach { assertFalse("$it in $names", it in names) }
    }

    @Test
    fun forgetWipesIt() {
        val c = cache()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        assertTrue(files().isNotEmpty())
        val panels = app.getSharedPreferences(HaPageData.PANEL_PREFS, android.content.Context.MODE_PRIVATE)
        panels.edit().putString("legacy", "sensor.a").commit()
        val cameras = HaPageData.prefs(app, HaPageData.CAMERA_PREFS)
        assertTrue(cameras.edit().putFloat("https://homeassistant.local/camera.door", 16f / 9f).commit())
        assertTrue(HaPageData.forget(app))
        assertTrue("the factory reset forgets camera aspect ratios", cameras.all.isEmpty())
        assertTrue("the factory reset forgets legacy History records", panels.all.isEmpty())
        assertFalse("the factory reset and sign-out remove the folder", dir.exists())
        // A cache that held them in memory reads nothing back either: the files were the truth.
        assertNull(load(cache()).config)
    }

    @Test
    fun aCorruptOrPartialFileIsIgnoredAndRemoved() {
        val c = cache()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val dash = files().single { it.name.startsWith("d-") }
        val server = files().single { it.name.startsWith("s-") }

        // Cut short mid-write (a crash before the rename can't do this, a full disk or a bad flash can).
        dash.writeBytes(dash.readBytes().copyOf(dash.length().toInt() - 20))
        server.writeText("{\"v\": 1, \"key\": \"")
        val b = load(cache())
        assertNull("a config that doesn't match its digest isn't drawn", b.config)
        assertNull(b.themes)
        assertFalse("and its file goes", dash.exists())
        assertFalse(server.exists())

        // Edited to say another thing whole: its digest no longer matches.
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val again = files().single { it.name.startsWith("d-") }
        again.writeText(again.readText().replace("Living", "Hacked"))
        assertNull(load(cache()).config)

        // Another key's file under this key's name.
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val other = WarmDashboardCache.Key.of(origin, "signin-b")!!
        c.putDashboard(other, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val mine = files().filter { it.name.startsWith("d-${key.digest}") }.single()
        val theirs = files().filter { it.name.startsWith("d-${other.digest}") }.single()
        theirs.copyTo(mine, overwrite = true)
        assertNull(load(cache()).config)

        // A `.tmp` a crash left is never read, and goes when the next process first uses the cache.
        val tmp = File(dir, "d-${key.digest}-0000000000000000.cfg.tmp").apply { writeText("partial") }
        load(cache())
        assertFalse(tmp.exists())
    }

    @Test
    fun keepsTheFourDashboardsUsedLastWithinTwoMegabytes() {
        val c = cache()
        (1..5).forEach { c.putDashboard(key, "d$it", FakeHaServer.DASHBOARD_JSON) }
        assertEquals(WarmDashboardCache.MAX_DASHBOARDS, files().count { it.name.startsWith("d-") })
        assertNull("the one used longest ago went", load(c, key, "d1").config)
        // Reading one marks it used: the next one out is d3, not d2.
        assertNotNull(load(c, key, "d2").config)
        c.putDashboard(key, "d6", FakeHaServer.DASHBOARD_JSON)
        assertNotNull(load(c, key, "d2").config)
        assertNull(load(c, key, "d3").config)

        // Bytes count too: two large configs leave room for nothing else.
        val big = JSONObject().put("title", "x".repeat(900 * 1024)).toString()
        c.putDashboard(key, "big1", big)
        c.putDashboard(key, "big2", big)
        val kept = files().filter { it.name.startsWith("d-") }
        assertTrue("${kept.sumOf { it.length() }} bytes", kept.sumOf { it.length() } <= WarmDashboardCache.MAX_DASHBOARD_BYTES)
        assertNotNull(load(c, key, "big2").config)

        // One past the limit on its own isn't kept, and its old entry goes.
        val huge = JSONObject().put("title", "x".repeat(2 * 1024 * 1024)).toString()
        c.putDashboard(key, "big2", huge)
        assertNull(load(c, key, "big2").config)
    }

    @Test
    fun theSameAnswerAgainWritesNothing() {
        val c = cache()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val server = files().single { it.name.startsWith("s-") }
        val dash = files().single { it.name.startsWith("d-") }
        server.setLastModified(5_000)
        val dashBytes = dash.readBytes()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        assertEquals("an unchanged server record isn't written again (every reconnect sends them)", 5_000, server.lastModified())
        assertTrue(dashBytes.contentEquals(dash.readBytes()))
    }

    @Test
    fun reconnectComparesEachAnswerWithTheRecordOnDisk() {
        val first = cache()
        first.putThemes(key, themes)
        first.putUserTheme(key, ProfileTheme("glass", false))
        first.putResources(key, resources)
        val c = cache()
        val stamp = now
        c.putThemes(key, themes)
        c.putUserTheme(key, ProfileTheme("glass", false))
        c.putResources(key, resources)
        assertEquals("no write on reconnect", stamp, now)

        c.putResources(key, resources.toList())
        assertFalse(load(cache()).resources!!.bubbleModules)
        c.putResources(key, resources.reversed())
        assertEquals(resources.reversed(), load(cache()).resources!!.toList())
        val updated = themes.copy(haVersion = "2026.12.2")
        c.putThemes(key, updated)
        val saved = load(cache())
        assertEquals(updated, saved.themes)
        assertEquals(ProfileTheme("glass", false), saved.userTheme)
        assertEquals(resources.reversed(), saved.resources!!.toList())
    }

    @Test
    fun aFailedServerWriteKeepsTheOldAnswerAndRetriesTheSameChange() {
        val c = cache()
        c.putThemes(key, themes)
        val old = ProfileTheme("glass", false)
        val changed = ProfileTheme("glass", true)
        c.putUserTheme(key, old)
        val tmp = File(dir, "s-${key.digest}.json.tmp")
        assertTrue(tmp.mkdir())
        c.putUserTheme(key, changed)
        assertEquals(old, load(c).userTheme)
        assertEquals(old, load(cache()).userTheme)
        if (tmp.exists()) assertTrue(tmp.delete())
        c.putUserTheme(key, changed)
        val saved = load(cache())
        assertEquals(changed, saved.userTheme)
        assertEquals(themes, saved.themes)
    }

    @Test
    fun removeDashboardForgetsOnlyThatOne() {
        val c = cache()
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        c.putDashboard(key, "admin-only", FakeHaServer.DASHBOARD_JSON)
        c.removeDashboard(key, "admin-only")
        assertNull(load(c, key, "admin-only").config)
        assertNotNull(load(c, key, "wall-test").config)
        assertNotNull(load(c, key, "wall-test").themes)
    }

    @Test
    fun aKeyFromBeforeASignOutWritesNothingMore() {
        val c = cache()
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        assertTrue(HaPageData.forgetWarmStart(app.cacheDir))
        // A page of the sign-in that went still had these queued.
        c.putThemes(key, themes)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        c.putResources(key, resources)
        assertTrue("nothing written back for the old key", files().isEmpty())
        // The next sign-in's key (made after the removal) writes as before.
        val next = WarmDashboardCache.Key.of(origin, "signin-c")!!
        c.putDashboard(next, "wall-test", FakeHaServer.DASHBOARD_JSON)
        assertNotNull(load(c, next).config)
    }

    @Test
    fun aFailedWriteLeavesNoTmpBehind() {
        val c = cache()
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        val target = files().single { it.name.startsWith("d-") }
        // Something the rename can't replace sits where the file goes.
        target.delete()
        target.mkdirs()
        File(target, "in-the-way").writeText("x")
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON.replace("Living", "Lounge"))
        assertTrue("no .tmp: ${dir.list().orEmpty().toList()}", dir.list().orEmpty().none { it.endsWith(".tmp") })
    }

    @Test
    fun aConfigThatDoesNotParseIsRemovedAndAServerRecordPastItsCapIsNotKept() {
        val c = cache()
        c.putDashboard(key, "wall-test", "not a config")
        assertEquals(1, files().count { it.name.startsWith("d-") })
        assertNull(load(cache()).config)
        assertTrue("whole, but not a config: it goes", files().none { it.name.startsWith("d-") })

        val many = JSONObject().put("default_theme", "default").put("themes", JSONObject().apply {
            for (i in 0 until 4000) put("theme-$i", JSONObject().put("primary-color", "#123456").put("note", "x".repeat(100)))
        })
        c.putThemes(key, ThemeCatalog.parse(many, "2026.12.1"))
        assertTrue("themes past the cap aren't kept", files().none { it.name.startsWith("s-") })
        // A file past the cap on disk (an older Vitro's) isn't read either.
        c.putUserTheme(key, ProfileTheme("glass"))
        val server = files().single { it.name.startsWith("s-") }
        server.writeText("{\"v\": 1, \"key\": \"${key.digest}\", \"pad\": \"${"x".repeat(WarmDashboardCache.MAX_SERVER_BYTES.toInt())}\"}")
        assertNull(load(cache()).userTheme)
        assertFalse(server.exists())
    }

    @Test
    fun aConfigJustUnderTwoMegabytesIsKeptWithItsHeader() {
        val c = cache()
        val body = JSONObject().put("title", "x".repeat(WarmDashboardCache.MAX_DASHBOARD_BYTES.toInt() - 40)).toString()
        assertTrue(body.toByteArray().size <= WarmDashboardCache.MAX_DASHBOARD_BYTES)
        c.putDashboard(key, "big", body)
        assertNotNull("the header doesn't count toward the cap", load(c, key, "big").config)
    }

    @Test
    fun keptStrategyPanelRestoresPanelIdentityWhileOrdinaryDashboardsStayNull() {
        val c = cache()
        c.putDashboard(key, "security", FakeHaServer.DASHBOARD_JSON)
        c.putDashboard(key, "wall-test", FakeHaServer.DASHBOARD_JSON)
        assertEquals("security", load(c, key, "security").config?.strategyPanel)
        assertNull(load(c, key, "wall-test").config?.strategyPanel)
    }

    @Test
    fun legacyCachedLiteralNullDefaultDarkThemeIsReadAsAbsent() {
        val c = cache()
        c.putThemes(key, ThemeCatalog.parse(JSONObject("""{"default_theme":"Ocean","themes":{"Ocean":{"primary-color":"#112233"}}}""")))
        val server = files().single { it.name.startsWith("s-") }
        val raw = JSONObject(server.readText())
        raw.getJSONObject("themes").getJSONObject("catalog").put("default_dark_theme", "null")
        server.writeText(raw.toString())

        val restored = load(cache()).themes!!
        assertNull("cached literal 'null' must be treated as absent", restored.defaultDarkTheme)
        assertEquals("Ocean", ThemeResolver.pickedName(restored, dark = true, overrideTheme = null))

        // A real theme literally named "null" is still preserved.
        raw.getJSONObject("themes").getJSONObject("catalog").getJSONObject("themes").put("null", JSONObject().put("primary-color", "#223344"))
        server.writeText(raw.toString())
        assertEquals("null", load(cache()).themes!!.defaultDarkTheme)
    }
}
