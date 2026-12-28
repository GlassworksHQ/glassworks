/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.web.HttpResponse
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What All panels asks of a panel beyond its settings ([ManageFleet]): only for a Home Assistant administrator. */
class ManageFleetTest {
    private val f = ManageFixture()
    private val b = f.Browser(host = "192.0.2.40:8099")
    private val auth = mapOf("authorization" to "Bearer ACCESS", "origin" to "http://192.0.2.41:8099")

    private fun get(path: String, headers: Map<String, String> = auth) = b.get(path, headers)
    private fun post(path: String, form: Map<String, String> = emptyMap(), headers: Map<String, String> = auth) = b.post(path, form, headers)
    private fun HttpResponse.json() = JSONObject(text())

    private val calls: List<Pair<String, () -> HttpResponse>> = listOf(
        "health" to { get(ManageFleet.HEALTH) }, "backup" to { get(ManageFleet.BACKUP) }, "screen" to { post(ManageFleet.SCREEN) },
        "identify" to { post(ManageFleet.IDENTIFY, mapOf("name" to "Kitchen panel")) }, "action" to { post(ManageFleet.ACTION, mapOf("action" to "restart")) },
    )

    private fun nothingHappened() {
        assertEquals(emptyList<Int>(), f.asked)
        assertEquals(emptyList<String>(), f.identified)
        assertEquals(emptyList<String>(), f.ran)
    }

    @Test fun nobodyButAnAdministratorGetsAnAnswer() {
        f.user = HaUser("Sam", isAdmin = false)
        for ((what, call) in calls) assertEquals(what, 403, call().status)
        f.user = null
        f.monoMs += 120_000
        for ((what, call) in calls) assertEquals(what, 401, call().status)
        nothingHappened()
    }

    /** A page on another site can post here, but it has no token; and a signed-in browser's cookie is no way in either. */
    @Test fun aCookieIsNoSignInHere() {
        b.signInWithHa()
        val without = mapOf("origin" to "http://192.0.2.40:8099")
        assertEquals(401, post(ManageFleet.SCREEN, headers = without).status)
        assertEquals(401, post(ManageFleet.ACTION, mapOf("action" to "restart"), without).status)
        assertEquals(401, get(ManageFleet.HEALTH, without).status)
        nothingHappened()
    }

    @Test fun aGetNeverTakesAPictureOrRunsAnything() {
        for (p in listOf(ManageFleet.SCREEN, ManageFleet.IDENTIFY, ManageFleet.ACTION)) assertEquals(p, 405, get("$p?action=restart&name=x").status)
        nothingHappened()
    }

    /** A connection that was there and is lost is a problem with or without the dashboard's sign-in; one that never was isn't. */
    @Test fun aLostHomeAssistantIsAProblemAlsoWithoutTheDashboardsSignIn() {
        fun tile(connected: Boolean, seen: Boolean, missing: Boolean) = AppManage.haTile("homeassistant.local", connected, seen, missing)
        for (missing in listOf(false, true)) {
            val lost = tile(connected = false, seen = true, missing = missing)
            assertEquals("Not connected", lost.value)
            assertEquals(Tile.Tone.PROBLEM, lost.tone)
            assertEquals("the way to the sign-in", if (missing) "/signin" else null, lost.href)
            f.status = f.status.copy(tiles = listOf(lost))
            assertEquals("the panel's own headline", dev.glassworks.i18n.Catalog("manage")("manage.overview.reconnecting"), PanelHealth(f.status).headline)
            val sent = get(ManageFleet.HEALTH).json().getJSONArray("tiles").getJSONObject(0)
            assertEquals("bad", sent.getString("tone"))
            assertEquals(if (missing) "Dashboard not signed in" else "homeassistant.local", sent.getString("detail"))
            assertEquals("never seen: not added yet", Tile.Tone.OFF, tile(connected = false, seen = false, missing = missing).tone)
        }
        assertEquals(Tile.Tone.OK, tile(connected = true, seen = true, missing = false).tone)
        val out = tile(connected = true, seen = true, missing = true)
        assertEquals(Tile.Tone.WORKING, out.tone)
        assertEquals("Dashboard not signed in · Sign in", out.detail)
        assertTrue("nothing to fix", PanelHealth(f.status.copy(tiles = listOf(out))).fine)
    }

    @Test fun healthSaysHowThePanelIsAndWhatItCanDo() {
        f.update = PanelUpdate("1.3.0", installing = false, tap = true)
        f.frameUpdate = PanelUpdate("1.1.0", installing = false)
        f.status = f.status.copy(panes = f.status.panes + PaneRow("camera", "Camera", PaneState(PaneState.Kind.PROBLEM, "Android refused the camera"), null))
        val h = get(ManageFleet.HEALTH).json()
        assertEquals("S1 Plus", h.getString("frame"))
        assertEquals("3 days, 4 h", h.getString("up").removePrefix("up "))
        assertEquals("its shape, for its drawing", 2.0, h.getDouble("aspect"), 0.001)
        assertEquals(listOf("ok", "ok", "ok", "off"), (0 until 4).map { h.getJSONArray("tiles").getJSONObject(it).getString("tone") })
        // Only what's wrong: a pane that's off, or whose hardware isn't there, is as it should be.
        assertEquals(1, h.getJSONArray("panes").length())
        assertEquals("Android refused the camera", h.getJSONArray("panes").getJSONObject(0).getString("detail"))
        assertEquals("1.3.0", h.getJSONObject("update").getString("version"))
        assertTrue(h.getJSONObject("update").getBoolean("tap"))
        assertEquals("1.1.0", h.getJSONObject("frameUpdate").getString("version"))
        assertFalse(h.getJSONObject("frameUpdate").getBoolean("installing"))
        assertTrue(h.getBoolean("screen"))
        assertEquals("""["reload","restart","update","install","install-frame","reboot","open-setup","close-setup"]""", h.getJSONArray("actions").toString())
        f.update = PanelUpdate(null, installing = false)
        f.frameUpdate = null
        f.canReboot = false
        f.canControlSetup = false
        assertEquals("nothing extra", """["reload","restart","update"]""", get(ManageFleet.HEALTH).json().getJSONArray("actions").toString())
    }

    @Test fun aPictureComesAsAJpegAndTheLogSaysWhoLooked() {
        val r = post(ManageFleet.SCREEN, mapOf("size" to "small"))
        assertEquals(200, r.status)
        assertEquals("image/jpeg", r.headers["Content-Type"])
        assertEquals("no-store", r.headers["Cache-Control"])
        assertEquals("0", r.headers[ManageFleet.ASLEEP])
        assertTrue("the page may read it", ManageFleet.ASLEEP in r.headers.getValue("Access-Control-Expose-Headers"))
        assertArrayEquals(byteArrayOf(-1, -40, 7), r.body)
        post(ManageFleet.SCREEN, mapOf("size" to "full"))
        assertEquals("no size a caller asks for goes past the full one", listOf(PanelScreen.SMALL, PanelScreen.FULL), f.asked)
        assertTrue(f.events.toString(), "Alex (from 192.0.2.41:8099) looked at the panel's screen" in f.events)
    }

    @Test fun noPictureSaysWhyAndNamesNobodyInTheLog() {
        f.shot = PanelScreen.Shot.Private
        assertEquals(409, post(ManageFleet.SCREEN).status)
        assertTrue(post(ManageFleet.SCREEN).json().getString("problem").contains("pictures leave those out"))
        f.shot = PanelScreen.Shot.Nothing
        assertEquals(409, post(ManageFleet.SCREEN).status)
        f.screen = null
        assertEquals(409, post(ManageFleet.SCREEN).status)
        assertFalse(f.events.toString(), f.events.any { "looked" in it })
    }

    /** A panel that never answers holds one worker for a while, and a second picture meanwhile is "busy", not a queue. */
    @Test fun oneSlowPictureDoesNotPileUp() {
        val asked = java.util.concurrent.CountDownLatch(1)
        var now = 0L
        var finish: (PanelScreen.Shot) -> Unit = {}
        val host = object : ManageHost by f.host {
            override val screen = object : PanelScreen {
                override fun picture(maxSide: Int, done: (PanelScreen.Shot) -> Unit) { finish = done; asked.countDown() }
                override fun identify(name: String): String? = null
            }
        }
        val fleet = ManageFleet(host, {}, pictureMs = 1_500, monoMs = { now })
        var first = 0
        val t = Thread { first = fleet.picture(100, null).status }.apply { start() }
        assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val second = fleet.picture(100, null)
        assertEquals(503, second.status)
        assertEquals("1", second.headers["Retry-After"])
        t.join(10_000)
        assertEquals("the slow one gives up", 503, first)
        assertEquals("the panel is still at the one nobody waits for", "1", fleet.picture(100, null).headers["Retry-After"])
        finish(PanelScreen.Shot.Nothing)
        assertEquals("done with it, it takes the next", null, fleet.picture(100, null).headers["Retry-After"])
        now += 61_000
        assertEquals("one that never ends doesn't hold it for good", null, fleet.picture(100, null).headers["Retry-After"])
    }

    @Test fun identifyShowsTheNameHomeAssistantHasAsPlainText() {
        assertEquals(200, post(ManageFleet.IDENTIFY, mapOf("name" to "  Kitchen\npanel\u0007 ")).status)
        post(ManageFleet.IDENTIFY, mapOf("name" to "x".repeat(500)))
        post(ManageFleet.IDENTIFY)
        assertEquals(listOf("Kitchenpanel", "x".repeat(PanelScreen.MAX_NAME), "Glassworks Panel"), f.identified)
        f.identifyAnswer = "It can't."
        val r = post(ManageFleet.IDENTIFY, mapOf("name" to "Kitchen panel"))
        assertEquals(409, r.status)
        assertEquals("It can't.", r.json().getString("problem"))
    }

    @Test fun operationalActionsRunAndDestructiveOnesStayOffTheApi() {
        f.update = PanelUpdate("1.3.0", installing = false)
        f.frameUpdate = PanelUpdate("1.1.0", installing = false)
        val allowed = listOf("reload", "restart", "update", "install", "install-frame", "reboot", "open-setup", "close-setup")
        for (a in allowed) assertEquals(a, 200, post(ManageFleet.ACTION, mapOf("action" to a)).status)
        assertEquals(allowed, f.ran)
        for (a in listOf("reset", "", "Restart")) assertEquals(a, 404, post(ManageFleet.ACTION, mapOf("action" to a)).status)
        assertEquals(allowed.size, f.ran.size)
        assertTrue(f.events.toString(), "Alex (from 192.0.2.41:8099) ran restart" in f.events)
        assertTrue(f.events.toString(), "Alex (from 192.0.2.41:8099) ran reboot" in f.events)

        f.canControlSetup = false
        assertEquals(404, post(ManageFleet.ACTION, mapOf("action" to "open-setup")).status)
        assertEquals(404, post(ManageFleet.ACTION, mapOf("action" to "close-setup")).status)
        assertEquals(allowed.size, f.ran.size)
    }

    @Test fun aSlowStartingActionAnswers202PendingInsteadOf200() {
        val fleet = ManageFleet(object : ManageHost by f.host {
            override val actions = object : PanelActions by f.actions {
                override fun installFrameUpdate() = ManageFleet.PENDING
            }
        }, {}, pending = ManageFleet.PENDING)
        val r = fleet.handle(dev.glassworks.web.HttpRequest("POST", ManageFleet.ACTION, emptyMap(),
            mapOf("content-type" to "application/x-www-form-urlencoded"),
            "action=install-frame".toByteArray(), "192.0.2.77"), "Alex")
        assertEquals(202, r.status)
        assertTrue(r.json!!.getBoolean("pending"))
    }

    /** The same file the Backup page gives, so any panel's Backup page restores it. */
    @Test fun aBackupIsTheFileTheBackupPageSaves() {
        val read = SettingsBackup.read(get(ManageFleet.BACKUP).text())
        assertTrue(read is SettingsBackup.Read.Ok)
        assertEquals(SettingsBackup.of(f.status, f.now).entries.map { it.key to it.value }, (read as SettingsBackup.Read.Ok).backup.entries.map { it.key to it.value })
    }

    @Test fun healthReportsGitCommitAndDisplay() {
        f.status = f.status.copy(
            gitCommit = "0123456789abcdef0123456789abcdef01234567",
            display = PanelDisplay(widthPx = 1024, heightPx = 600, density = 1.5f, densityDpi = 240),
        )
        val h = get(ManageFleet.HEALTH).json()
        assertEquals("0123456789abcdef0123456789abcdef01234567", h.getString("git_commit"))
        val disp = h.getJSONObject("display")
        assertEquals(1024, disp.getInt("width"))
        assertEquals(600, disp.getInt("height"))
        assertEquals(1.5, disp.getDouble("density"), 0.001)
        assertEquals(240, disp.getInt("dpi"))
    }
}
