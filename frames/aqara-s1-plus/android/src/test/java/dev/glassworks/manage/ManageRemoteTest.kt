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
import org.junit.Test

/** Remote control ([ManageRemote]): who may, what it takes, and every way it ends. */
class ManageRemoteTest {
    private val f = ManageFixture().apply { remoteAllowed = true }
    private val b = f.Browser().also { it.signInWithHa() }
    private val csrf = b.csrf()

    private fun send(path: String, form: Map<String, String> = emptyMap(), from: ManageFixture.Browser = b, token: String = csrf) = from.post(path, form + ("csrf" to token))
    private fun HttpResponse.problem() = JSONObject(text()).getString("problem")
    private fun start() = send(ManageRemote.START)
    private val tap = mapOf("g" to "0.5,0.25,0;0.5,0.25,70")

    private fun codeBrowser() = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", false, f.haBase).first }

    // ------------------------------------------------------------------ who may

    @Test fun nothingWorksUntilThePanelAllowsIt() {
        f.remoteAllowed = false
        assertEquals(403, start().status)
        assertEquals(410, send(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
        assertTrue(f.touches.isEmpty())
        val page = b.get(ManageRemote.PATH).text()
        assertTrue(page, page.contains("Remote control is off") && page.contains("data-allowed=\"\""))
        // Looking takes only the sign-in, as from All panels.
        assertEquals("image/jpeg", send(ManageRemote.PICTURE).headers["Content-Type"])
    }

    /** The panel's code signs a browser in for up to 30 days: it's no Home Assistant administrator. */
    @Test fun aBrowserSignedInWithThePanelsCodeNeitherSeesNorTouches() {
        val code = codeBrowser()
        val token = code.csrf()
        for (p in ManageRemote.ACTIONS) assertEquals(p, 403, send(p, tap, code, token).status)
        assertTrue(f.asked.isEmpty() && f.touches.isEmpty())
        val page = code.get(ManageRemote.PATH).text()
        assertFalse(page, page.contains("<script"))
        assertTrue(page.contains("only to a Home Assistant administrator"))
    }

    @Test fun anotherSiteOrAnOldFormGetsNothing() {
        start()
        assertEquals(403, b.post(ManageRemote.TOUCH, tap + ("csrf" to csrf), mapOf("origin" to "http://evil.example")).status)
        assertEquals(403, send(ManageRemote.TOUCH, tap, token = "another").status)
        assertEquals("signed out, the script gets an answer it can read", 401, f.Browser().post(ManageRemote.TOUCH, tap).status)
        for (p in ManageRemote.ACTIONS) assertEquals("$p isn't a page", 404, b.get(p).status)
        assertTrue(f.touches.isEmpty())
    }

    @Test fun thePageLoadsItsOwnScriptAndTalksToThisPanelOnly() {
        val r = b.get(ManageRemote.PATH)
        val csp = r.headers.getValue("Content-Security-Policy")
        assertTrue(csp, csp.contains("script-src 'self';") && csp.contains("connect-src 'self';") && csp.contains("img-src 'self' blob:;"))
        assertTrue(r.text().contains("data-allowed=\"1\""))
    }

    /** The script or what it loads may not arrive: the page says so itself, with a way to try again. The script takes that away. */
    @Test fun thePageSaysWhatToDoWhenItsScriptDoesntLoad() {
        val html = b.get(ManageRemote.PATH).text().substringAfter("id=\"gw-remote\"").substringBefore("</section>")
        assertTrue(html, html.contains("<p class=\"rmn rmw\">Loading. If nothing shows up in a few seconds, reload the page. <a href=\"/remote\">Reload</a></p>"))
        assertTrue("without JavaScript, only that it needs it", html.contains("<noscript><style>.rmw{display:none}</style>"))
    }

    // ------------------------------------------------------------------ in control

    @Test fun controlShowsOnThePanelAndTouchesLand() {
        assertEquals(200, start().status)
        assertEquals("Alex", f.banner)
        assertEquals(200, send(ManageRemote.TOUCH, tap).status)
        assertEquals(listOf(0.5f to 0.25f, 0.5f to 0.25f), f.touches.single().points.map { it.x to it.y })
        assertEquals(200, send(ManageRemote.KEY, mapOf("k" to "back")).status)
        assertEquals(listOf(PanelScreen.Key.BACK), f.pressed)
        f.touchAnswer = "Something is in front."
        assertEquals("Something is in front.", send(ManageRemote.TOUCH, tap).problem())
        assertTrue(f.events.toString(), "Alex took remote control of the panel" in f.events)
    }

    /** No banner, no control: the person at the panel couldn't know, or stop it. */
    @Test fun aPanelThatCannotSaySoIsNotControlled() {
        f.bannerAnswer = "It can't draw."
        assertEquals("It can't draw.", start().problem())
        assertEquals(410, send(ManageRemote.TOUCH, tap).status)
        assertTrue(f.touches.isEmpty())
    }

    @Test fun oneBrowserAtATime() {
        start()
        f.user = HaUser("Sam", isAdmin = true)
        val other = f.Browser().also { it.signInWithHa() }
        val token = other.csrf()
        assertEquals("Alex is controlling this panel now.", send(ManageRemote.START, from = other, token = token).problem())
        assertEquals(410, send(ManageRemote.TOUCH, tap, other, token).status)
        send(ManageRemote.STOP, from = other, token = token)
        assertEquals("another browser's Stop isn't this one's", 200, send(ManageRemote.TOUCH, tap).status)
        assertEquals("the same browser again is no second control", 200, start().status)
    }

    @Test fun aLineInTheLogForALookButNotForEveryPictureInControl() {
        send(ManageRemote.PICTURE)
        assertEquals(1, f.events.count { "looked at" in it })
        start()
        repeat(5) { assertEquals(200, send(ManageRemote.PICTURE, mapOf("live" to "1")).status) }
        assertEquals(1, f.events.count { "looked at" in it })
    }

    /** The page sends no touch on an old picture, but a slow network can hold one up on its way here. */
    @Test fun aTouchThatArrivesLateDoesNotLand() {
        start()
        fun seen() = send(ManageRemote.PICTURE, mapOf("live" to "1")).also { assertEquals(200, it.status) }.headers.getValue(ManageRemote.SEEN_HEADER)
        val first = seen()
        f.monoMs += ManageRemote.FRESH_MS
        assertEquals(200, send(ManageRemote.TOUCH, tap + (ManageRemote.SEEN to first)).status)
        f.touches.clear()
        f.monoMs += 1_000
        val late = send(ManageRemote.TOUCH, tap + (ManageRemote.SEEN to first))
        assertEquals(409, late.status)
        assertTrue(late.problem().startsWith("The connection is too slow"))
        assertTrue(f.touches.isEmpty())
        assertEquals("a long drag takes its time", 200, send(ManageRemote.TOUCH, mapOf("g" to "0.5,0.25,0;0.5,0.5,5000", ManageRemote.SEEN to first)).status)
        assertEquals("the next picture is fresh", 200, send(ManageRemote.TOUCH, tap + (ManageRemote.SEEN to seen())).status)
        assertEquals("Back needs no picture", 200, send(ManageRemote.KEY, mapOf("k" to "back")).status)
    }

    @Test fun onlyAGestureOnTheScreenIsOne() {
        start()
        for (g in listOf("", "0.5,0.5", "0.5,0.5,10", "1.2,0.5,0", "0.5,-0.1,0", "NaN,0.5,0", "0.5,0.5,0;0.5,0.5,-1", "0.5,0.5,0;0.5,0.5,90;0.5,0.5,80", "0.5,0.5,0;0.5,0.5,10001",
            (0..200).joinToString(";") { "0.5,0.5,$it" })) assertEquals(g.take(40), 400, send(ManageRemote.TOUCH, mapOf("g" to g)).status)
        assertEquals(400, send(ManageRemote.KEY, mapOf("k" to "power")).status)
        assertTrue(f.touches.isEmpty() && f.pressed.isEmpty())
    }

    // ------------------------------------------------------------------ how it ends

    private fun over(why: String) {
        assertNull("$why: the panel no longer says so", f.banner)
        assertEquals(why, 410, send(ManageRemote.TOUCH, tap).status)
        assertEquals("$why: no more pictures as part of it", 410, send(ManageRemote.PICTURE, mapOf("live" to "1")).status)
        assertTrue(f.touches.isEmpty())
    }

    @Test fun stopInTheBrowserEndsIt() { start(); send(ManageRemote.STOP); over("Stop") }

    @Test fun stopAtThePanelEndsIt() { start(); f.stopAtPanel(); over("Stop at the panel") }

    @Test fun turningItOffInSecurityEndsItAtOnce() {
        start()
        f.remoteAllowed = false
        assertEquals(410, send(ManageRemote.TOUCH, tap).status)
        over("turned off")
    }

    @Test fun aBrowserThatWentAwayEndsItAndTheBannerGoesByItself() {
        start()
        f.monoMs += ManageRemote.QUIET_MS + 1
        f.server.sweep()
        over("gone quiet")
    }

    @Test fun picturesAloneDoNotKeepItForever() {
        start()
        repeat((ManageRemote.IDLE_MS / 10_000).toInt()) { f.monoMs += 10_000; send(ManageRemote.PICTURE, mapOf("live" to "1")) }
        f.monoMs += 10_000
        f.server.sweep()
        over("nobody touched anything")
    }

    @Test fun thePagesEndEndsIt() {
        start()
        f.server.stop()
        assertNull(f.banner)
    }

    // ------------------------------------------------------------------ still an administrator

    /** A session lasts up to 30 days; being an administrator may not. */
    @Test fun someoneWhoIsNoLongerAnAdministratorLosesTheScreenAndControl() {
        start()
        f.user = HaUser("Alex", isAdmin = false)
        assertEquals("Home Assistant's word holds a few minutes", 200, send(ManageRemote.TOUCH, tap).status)
        f.touches.clear()
        f.monoMs += ManageServer.CONFIRM_MS + 1
        send(ManageRemote.PICTURE, mapOf("live" to "1")).let { assertEquals(401, it.status); assertTrue(it.problem().contains("isn't a Home Assistant administrator")) }
        assertNull(f.banner)
        assertTrue("signed out of Manage too", f.sessions.list(f.haBase).isEmpty())
        for (p in listOf(ManageRemote.PICTURE, ManageRemote.START, ManageRemote.TOUCH, ManageRemote.KEY)) assertEquals(p, 401, send(p, tap).status)
        assertTrue(f.touches.isEmpty() && f.asked.isEmpty())
    }

    @Test fun aSignInHomeAssistantTookBackEndsItToo() {
        start()
        f.refreshAnswer = HaGateway.Tokens.Failed("revoked", refused = true)
        f.monoMs += ManageServer.CONFIRM_MS + 1
        assertEquals(403, send(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
    }

    /** An account turned off keeps its sign-in in Home Assistant, so it isn't "refused", but nobody watches with it. */
    @Test fun anAccountTurnedOffEndsItToo() {
        start()
        f.refreshAnswer = HaGateway.Tokens.Failed("access_denied", denied = true)
        f.monoMs += ManageServer.CONFIRM_MS + 1
        assertEquals(403, send(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
        assertEquals(403, send(ManageRemote.START).status)
    }

    /** A token Home Assistant no longer takes is a no, not an outage. */
    @Test fun aTokenHomeAssistantRefusesEndsItToo() {
        start()
        f.refusedTokens += "ACCESS-RENEWED"
        f.monoMs += ManageServer.CONFIRM_MS + 1
        assertEquals(403, send(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
        assertEquals(403, send(ManageRemote.START).status)
    }

    /** Opened from another panel's All panels: that sign-in is a long-lived token, checked and running out like any other. */
    @Test fun aSignInFromAllPanelsEndsTheSameWay() {
        val other = f.Browser()
        fun opened() = other.post(ManageServer.HANDOFF, mapOf("token" to "ACCESS", "next" to "/"), mapOf("origin" to "http://192.0.2.41:8099"))
        opened()
        assertEquals(1, f.madeLongLived.size)
        fun go(path: String, form: Map<String, String> = emptyMap()) = send(path, form, from = other, token = other.csrf())
        assertEquals(200, go(ManageRemote.START).status)
        f.refusedTokens += "LONG-LIVED"
        f.monoMs += ManageServer.CONFIRM_MS + 1
        assertEquals(403, go(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
        assertEquals("one Home Assistant turned away is over for good", 403, go(ManageRemote.START).status)
        f.longLivedAnswer = "LONG-LIVED-2"
        opened()
        assertEquals(200, go(ManageRemote.START).status)
        send(ManageRemote.STOP, from = other, token = other.csrf())
        f.monoMs += ManageServer.LONG_LIVED_USE_MS
        assertEquals("past its time", 403, go(ManageRemote.START).status)
        assertNull(f.banner)
    }

    @Test fun anOutageKeepsNobodyInControlForGood() {
        start()
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        val tries = (ManageServer.OUTAGE_MS / 10_000).toInt()
        repeat(tries - 1) { f.monoMs += 10_000; assertEquals(200, send(ManageRemote.TOUCH, tap).status) }
        f.monoMs += 10_000
        assertEquals("not a minute more", 403, send(ManageRemote.TOUCH, tap).status)
        assertNull(f.banner)
    }

    /** Home Assistant down says nothing about the person: control goes on, asking once a minute; nobody new gets in. */
    @Test fun homeAssistantDownStopsNobodyInControlAndLetsNobodyIn() {
        start()
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        f.refreshed.clear()
        // The browser is there all along, as a real one is: it asks for a picture every few seconds.
        repeat((ManageServer.CONFIRM_MS / 10_000).toInt()) { f.monoMs += 10_000; assertEquals(200, send(ManageRemote.PICTURE, mapOf("live" to "1")).status) }
        repeat(5) { assertEquals(200, send(ManageRemote.PICTURE, mapOf("live" to "1")).status) }
        assertEquals("not on every request", 1, f.refreshed.size)
        send(ManageRemote.STOP)
        f.monoMs += 61_000
        assertTrue(start().problem().contains("couldn't check with Home Assistant"))
        assertNull(f.banner)
    }

    /** After an app restart the panel keeps no Home Assistant sign-in for a remembered browser, so it can't ask. */
    @Test fun aRememberedBrowserWithNoSignInKeptSignsInAgainFirst() {
        val old = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val r = send(ManageRemote.PICTURE, from = old, token = old.csrf())
        assertEquals(403, r.status)
        assertTrue(r.problem().contains("Continue with Home Assistant"))
        assertTrue("its page offers it right there", org.json.JSONObject(r.text()).getBoolean("signIn"))
        assertTrue(f.asked.isEmpty())
    }

    @Test fun signingOutEndsIt() {
        start()
        send("/manage/signout")
        assertNull(f.banner)
        assertEquals(401, send(ManageRemote.TOUCH, tap).status)
        assertTrue(f.touches.isEmpty())
    }
}
