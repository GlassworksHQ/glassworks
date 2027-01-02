/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Overview's live screen (#4449): who may watch, that the panel says so, and every way it ends. Its script's own tests are overview-core.test.mjs. */
class ManageLiveScreenTest {
    private val f = ManageFixture()
    private val b = f.Browser()
    private lateinit var csrf: String

    @Before fun signIn() {
        f.remoteAllowed = true
        b.signInWithHa()
        csrf = b.csrf()
    }

    private val watching = mapOf("watch" to "1")
    /** The live view last begun, as the page knows it: its pictures and its Stop name it. */
    private var view = "1"
    private fun viewing(id: String = view) = mapOf("watch" to id)
    private fun send(path: String, form: Map<String, String> = watching, from: ManageFixture.Browser = b, token: String = csrf) = from.post(path, form + ("csrf" to token))
    private fun HttpResponse.problem() = JSONObject(text()).getString("problem")
    private fun start(from: ManageFixture.Browser = b, token: String = csrf) = send(ManageRemote.START, from = from, token = token).also { r ->
        if (r.status == 200) view = JSONObject(r.text()).getString("watch")
    }
    private fun picture(from: ManageFixture.Browser = b, token: String = csrf, id: String = view) = send(ManageRemote.PICTURE, viewing(id), from, token)
    private fun stop(from: ManageFixture.Browser = b, token: String = csrf, id: String = view) = send(ManageRemote.STOP, viewing(id), from, token)
    private fun HttpResponse.isPicture() = headers["Content-Type"] == "image/jpeg"

    /** An answer without a picture, which no browser keeps either. */
    private fun HttpResponse.isNo(why: String, code: Int) {
        assertEquals(why, code, status)
        assertEquals("$why: kept nowhere", "no-store", headers["Cache-Control"])
        assertFalse(why, isPicture())
    }

    private fun codeBrowser() = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", false, f.haBase).first }
    private fun sam(): Pair<ManageFixture.Browser, String> {
        f.user = HaUser("Sam", isAdmin = true)
        return f.Browser().also { it.signInWithHa() }.let { it to it.csrf() }
    }

    private fun over(why: String) {
        assertNull("$why: the panel no longer says so", f.watcher)
        val before = f.asked.size
        picture().isNo(why, 410)
        assertEquals("$why: nothing is drawn for it", before, f.asked.size)
    }

    // ------------------------------------------------------------------ the page

    @Test fun thePageShowsTheDrawingFirstAndItsScriptOnlyToWhoMayWatch() {
        val r = b.get("/")
        val html = r.text()
        assertTrue(html, html.contains("id=\"gw-live\"") && html.contains("/manage/js/overview.js"))
        assertTrue("the drawing", html.substringAfter("class=\"scrn\">").startsWith("<svg"))
        assertTrue("a way without scripts", html.contains("href=\"/remote\""))
        val csp = r.headers.getValue("Content-Security-Policy")
        assertTrue(csp, csp.contains("script-src 'self';") && csp.contains("connect-src 'self';") && csp.contains("img-src 'self' blob:;") && csp.contains("frame-ancestors 'none'"))
        assertEquals("no-store", r.headers["Cache-Control"])
        assertTrue("nothing is drawn for a page that's only open", f.asked.isEmpty() && f.watcher == null)

        fun plain(r: HttpResponse, why: String) {
            assertFalse(why, r.text().contains("<script"))
            assertFalse(why, r.headers.getValue("Content-Security-Policy").contains("script-src"))
        }
        f.remoteAllowed = false
        plain(b.get("/"), "not allowed at the panel")
        assertTrue(b.get("/").text().contains("href=\"/security\">Allow it in Security"))
        f.remoteAllowed = true
        plain(codeBrowser().get("/"), "signed in with the panel's code")
        f.screen = null
        plain(b.get("/"), "a panel without a screen to show")
    }

    @Test fun thePageBehindADialogHasNoScript() {
        assertFalse(b.post("/action/reboot", mapOf("csrf" to csrf)).text().contains("overview.js"))
        val code = codeBrowser()
        code.post("/action/reboot", mapOf("csrf" to code.csrf()))
        assertFalse(code.get("/confirm/reboot").text().contains("overview.js"))
    }

    // ------------------------------------------------------------------ who may

    @Test fun thePanelsCodeAloneGetsNoPicture() {
        val code = codeBrowser()
        val token = code.csrf()
        start(code, token).isNo("to start", 403)
        picture(code, token).isNo("a picture", 403)
        assertTrue(f.asked.isEmpty() && f.watcher == null)
    }

    @Test fun nobodyWatchesUntilThePanelAllowsIt() {
        f.remoteAllowed = false
        assertEquals(403, start().status)
        assertEquals("nor without starting", 410, picture().status)
        assertTrue(f.asked.isEmpty() && f.watcher == null)
    }

    @Test fun anotherSiteOrAnOldFormGetsNothing() {
        assertEquals(403, b.post(ManageRemote.START, watching + ("csrf" to csrf), mapOf("origin" to "http://evil.example")).status)
        assertEquals(403, start(token = "another").status)
        assertEquals(401, f.Browser().post(ManageRemote.START, watching).status)
        assertNull(f.watcher)
    }

    /** Every picture is checked, as on Remote: Home Assistant's word holds [ManageServer.CONFIRM_MS] at most. */
    @Test fun someoneWhoIsNoLongerAnAdministratorSeesNothingMore() {
        start()
        f.user = HaUser("Alex", isAdmin = false)
        val asked = f.userChecks.size
        f.monoMs += ManageServer.CONFIRM_MS - ManageRemote.WATCH_MS / 2
        start()
        assertTrue(picture().isPicture())
        assertEquals("its word still holds", asked, f.userChecks.size)
        repeat(7) { f.monoMs += 10_000; if (f.watcher != null) picture() }
        assertTrue("asked again", f.userChecks.size > asked)
        assertNull(f.watcher)
        val drawn = f.asked.size
        assertEquals("signed out of Manage too", 401, picture().status)
        assertEquals(401, start().status)
        assertEquals(drawn, f.asked.size)
    }

    /** In control, an outage is bridged for a while. Watching isn't worth that: without an answer it ends. */
    @Test fun withoutHomeAssistantsWordItEnds() {
        start()
        f.monoMs += ManageServer.CONFIRM_MS - 15_000
        start()
        assertEquals("Alex", f.watcher)
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        f.monoMs += 16_000
        assertEquals(403, picture().status)
        assertNull(f.watcher)
    }

    /** The extra time an outage gives whoever is in control isn't a yes to watch with. */
    @Test fun controlsExtraTimeIsNoYesToWatch() {
        send(ManageRemote.START, emptyMap())
        assertEquals("Alex", f.banner)
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        repeat((ManageServer.CONFIRM_MS / 10_000).toInt()) { f.monoMs += 10_000; assertEquals("control is bridged", 200, send(ManageRemote.PICTURE, mapOf("live" to "1")).status) }
        start().isNo("not while in control either", 403)
        assertEquals("and asking doesn't end the control", "Alex", f.banner)
        send(ManageRemote.STOP, emptyMap())
        assertNull(f.banner)
        start().isNo("without Home Assistant's word", 403)
        assertNull(f.watcher)
    }

    // ------------------------------------------------------------------ while someone watches

    @Test fun thePanelSaysWhoWatchesAndNothingLands() {
        assertEquals(200, start().status)
        assertEquals("Alex", f.watcher)
        assertNull("not in control", f.banner)
        assertTrue(picture().isPicture())
        val tap = mapOf("g" to "0.5,0.25,0;0.5,0.25,70")
        for (more in listOf(emptyMap(), watching)) {
            assertEquals(410, send(ManageRemote.TOUCH, tap + more).status)
            assertEquals(410, send(ManageRemote.KEY, mapOf("k" to "back") + more).status)
        }
        assertTrue(f.touches.isEmpty() && f.pressed.isEmpty())
    }

    /** No banner, no pictures: the person at the panel couldn't know, or stop it. */
    @Test fun aPanelThatCannotSaySoIsNotWatched() {
        f.bannerAnswer = "It can't draw."
        assertEquals("It can't draw.", start().problem())
        assertEquals(410, picture().status)
        assertTrue(f.asked.isEmpty())
    }

    @Test fun picturesAreSmallKeptNowhereAndOneLineInTheLog() {
        start()
        repeat(5) {
            val r = picture()
            assertTrue(r.isPicture())
            assertEquals("no-store", r.headers["Cache-Control"])
        }
        assertEquals(List(5) { PanelScreen.SMALL }, f.asked.toList())
        stop()
        assertEquals(listOf("Alex watches the panel's screen", "Alex's live view ends"), f.events.filter { "panel's screen" in it || "live view" in it })
    }

    @Test fun aDarkOrPrivateScreenIsNotShownAndItGoesOn() {
        start()
        f.shot = PanelScreen.Shot.Picture(byteArrayOf(-1, -40, 7), 640, 320, asleep = true)
        picture().let { it.isNo("dark", 409); assertTrue(it.problem().contains("dark")) }
        f.shot = PanelScreen.Shot.Private
        picture().isNo("private", 409)
        assertEquals("Alex", f.watcher)
        f.shot = PanelScreen.Shot.Picture(byteArrayOf(-1, -40, 7), 640, 320, asleep = false)
        assertTrue(picture().isPicture())
    }

    // ------------------------------------------------------------------ how it ends

    @Test fun stopInTheBrowserEndsIt() { start(); stop(); over("Stop") }

    @Test fun stopAtThePanelEndsIt() { start(); f.stopAtPanel(); over("Stop at the panel") }

    /** The next picture sees it, before anything is drawn. */
    @Test fun turningItOffInSecurityEndsItAtOnce() {
        start()
        f.remoteAllowed = false
        picture().isNo("turned off", 410)
        over("turned off")
        assertTrue("no picture since", f.asked.isEmpty())
    }

    @Test fun signingOutEndsIt() {
        start()
        b.post("/manage/signout", mapOf("csrf" to csrf))
        assertNull(f.watcher)
    }

    /** A tab closed or asleep asks for nothing: the banner goes by itself. */
    @Test fun aBrowserThatWentAwayEndsIt() {
        start()
        f.monoMs += ManageRemote.QUIET_MS + 1
        f.server.sweep()
        assertNull(f.watcher)
    }

    @Test fun itEndsAfterAWhileHoweverManyPicturesCameUnlessAskedForAgain() {
        start()
        fun look(ms: Long) { repeat((ms / 10_000).toInt()) { f.monoMs += 10_000; picture() } }
        look(ManageRemote.WATCH_MS - 10_000)
        assertEquals("Alex", f.watcher)
        start()
        look(ManageRemote.WATCH_MS)
        assertEquals("asked for again, it goes on", "Alex", f.watcher)
        look(20_000)
        over("its time is up")
    }

    /** Stop pressed while the panel is still drawing: that picture doesn't go out. */
    @Test fun aPictureUnderWayWhenItEndsStaysAtThePanel() {
        val screen = f.screen!!
        f.screen = object : PanelScreen by screen {
            override fun picture(maxSide: Int, done: (PanelScreen.Shot) -> Unit) { f.stopAtPanel(); screen.picture(maxSide, done) }
        }
        start()
        assertEquals(410, picture().status)
        assertNull(f.watcher)
    }

    /** Stop, then on again at once: the network can bring the two in the other order, and another tab can start its own. */
    @Test fun aLateStopOrPictureOfTheViewBeforeDoesNothingToTheNext() {
        start()
        val first = view
        start()
        assertTrue("its own number", view != first)
        stop(id = first)
        assertEquals("Alex", f.watcher)
        assertTrue(picture().isPicture())
        val drawn = f.asked.size
        picture(id = first).isNo("the one before is over", 410)
        assertEquals("nothing is drawn for it", drawn, f.asked.size)
        stop()
        over("its own Stop")
    }

    /** A picture still being drawn when its view ends stays at the panel, though the same person watches again by then. */
    @Test fun aPictureUnderWayIsNotTheNextViews() {
        val screen = f.screen!!
        var again = false
        f.screen = object : PanelScreen by screen {
            override fun picture(maxSide: Int, done: (PanelScreen.Shot) -> Unit) {
                if (!again) { again = true; f.stopAtPanel(); start() }
                screen.picture(maxSide, done)
            }
        }
        start()
        picture().isNo("of the view that ended", 410)
        assertEquals("the next one goes on", "Alex", f.watcher)
        assertTrue(picture().isPicture())
    }

    // ------------------------------------------------------------------ with others, and with Remote

    @Test fun oneBrowserAtATimeAndControlComesFirst() {
        start()
        val (other, token) = sam()
        assertEquals("Alex is watching this panel now.", start(other, token).problem())
        assertEquals("nor by asking for the picture alone", 410, picture(other, token).status)
        stop(other, token)
        assertEquals("another browser's Stop isn't this one's", "Alex", f.watcher)

        assertEquals("whoever takes control ends it", 200, send(ManageRemote.START, emptyMap(), other, token).status)
        assertEquals("Sam", f.banner)
        over("Sam took control")
        assertEquals("Sam is controlling this panel now.", start().problem())
        assertEquals("Sam", f.banner)
    }

    /** The same person's Overview and Remote, side by side: closing the one doesn't end the other. */
    @Test fun theOverviewsStopLeavesTheSamePersonsControlAlone() {
        start()
        send(ManageRemote.START, emptyMap())
        assertEquals("Alex", f.banner)
        assertEquals("the live view is over", 410, picture().status)
        stop()
        assertEquals("Alex", f.banner)
        assertTrue(send(ManageRemote.PICTURE, mapOf("live" to "1")).isPicture())
        send(ManageRemote.STOP, emptyMap())
        assertNull(f.banner)
    }
}
