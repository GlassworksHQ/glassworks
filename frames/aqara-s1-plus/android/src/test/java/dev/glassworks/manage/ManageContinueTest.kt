/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Continue with Home Assistant where something needs its word first: back on the same page after, with what was typed there
 * but for its secrets, and nothing sent or run by itself. With Home Assistant down nobody is sent to a page that won't load.
 */
class ManageContinueTest {
    private val runs = ArrayList<String>()
    private val erase = SettingsItem.Action("Erase", { "" }, "Erase", confirm = SettingsItem.Confirm("Erase it all?", "Everything goes.", "Erase"), needsCode = true) { d -> runs += "erase"; d(null) }
    private val open = SettingsItem.Action("Open up", { "" }, "Open", needsCode = true) { d -> runs += "open"; d(null) }
    private val stream = SettingsItem.SignIn("Stream sign-in", { true }, { "stored-user" }) { _, d -> d(null) }
    private val section = SettingsSection("camera", "Camera", listOf(erase, open, stream))
    private val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = f.status.sections + section) } }
    private fun key(i: SettingsItem) = SettingsChange.changeable(section).first { it.second === i }.first

    /** A browser signed in with Home Assistant whose kept sign-in is over. */
    private fun stale(remember: Boolean = true) = f.Browser().also {
        it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", remember, f.haBase).first
    }

    /** Continue, as the page [b] got offers it, and Home Assistant's login: where it comes back to. */
    private fun ManageFixture.Browser.continues(page: dev.glassworks.web.HttpResponse): dev.glassworks.web.HttpResponse {
        assertEquals(403, page.status)
        val next = Regex("name=\"next\" value=\"([^\"]*)\"").find(page.text())!!.groupValues[1].replace("&amp;", "&")
        val start = post("/manage/ha", mapOf("next" to next, "remember" to "1"))
        val state = dev.glassworks.web.HttpServer.parseQuery(start.headers["Location"]!!.substringAfter('?'))["state"]!!
        val back = get("/manage/callback?code=CODE&state=$state", mapOf("sec-fetch-site" to "cross-site"))
        assertTrue("to the page it was on", back.text().contains("0;url=" + next.replace("&", "&amp;")))
        return get(next)
    }

    private fun settings(b: ManageFixture.Browser, item: SettingsItem, vararg more: Pair<String, String>) =
        b.post("/settings", mapOf("csrf" to b.csrf(), "section" to section.id, "key" to key(item), *more))

    @Test fun anActionsQuestionIsThereAgainAndRunsOnlyOnceItsAnswered() {
        val b = stale()
        val page = b.continues(settings(b, erase, "value" to SettingsItem.Action.RUN))
        assertTrue(page.text().contains("Erase it all?"))
        assertTrue("nothing ran by itself", runs.isEmpty())
        assertEquals(303, settings(b, erase, "value" to SettingsItem.Action.RUN, "answer" to page.answer()!!).status)
        assertEquals(listOf("erase"), runs)
        assertFalse("once only", b.get("/camera").text().contains("Erase it all?"))
    }

    @Test fun anActionWithoutAQuestionNeverRunsByItself() {
        val b = stale()
        val page = b.continues(settings(b, open, "value" to SettingsItem.Action.RUN))
        assertEquals(200, page.status)
        assertTrue(runs.isEmpty())
    }

    @Test fun rebootAsksAgain() {
        val b = stale()
        val page = b.continues(b.post("/action/reboot", mapOf("csrf" to b.csrf())))
        assertTrue(page.answer() != null && page.text().contains("action=\"/action/reboot\""))
        assertTrue(f.ran.isEmpty())
    }

    @Test fun aSignInsUserNameComesBackAndItsPasswordDoesnt() {
        val b = stale()
        val page = b.continues(settings(b, stream, "user" to "garden", "password" to "hunter2-secret")).text()
        assertTrue(page.contains("name=\"user\" value=\"garden\""))
        assertFalse(page.contains("hunter2-secret"))
    }

    @Test fun aTokensNameAndTicksComeBack() {
        val b = stale()
        val page = b.continues(b.post("/security/clients/create", mapOf("csrf" to b.csrf(), "service" to "manage-api", "name" to "Night \"script\"", "scope.screen" to "1"))).text()
        assertTrue(page.contains("value=\"Night &quot;script&quot;\""))
        assertTrue(page.contains("<details class=\"mkt\" open>"))
        assertTrue(page.contains("<option value=\"manage-api\" selected>"))
        assertTrue(page.contains("name=\"scope.screen\" value=\"1\" checked"))
        assertTrue("as it was left", page.contains("name=\"scope.diagnostics\" value=\"1\">"))
        assertTrue("none made by itself", f.clients.list(f.haBase).isEmpty())
    }

    @Test fun optimizeComesBackToAbout() {
        val b = stale()
        val page = b.post("/action/optimize", mapOf("csrf" to b.csrf()))
        assertTrue(page.text().contains("name=\"next\" value=\"/about\""))
        b.continues(page)
        assertEquals("nothing runs by itself", 0, f.optimizeRequests)
    }

    @Test fun someoneElseFindsNothingOfIt() {
        val b = stale()
        val asked = settings(b, erase, "value" to SettingsItem.Action.RUN)
        f.user = HaUser("Sam", isAdmin = true)
        assertFalse(b.continues(asked).text().contains("Erase it all?"))
    }

    @Test fun nothingComesBackBeforeTheSignIn() {
        val b = stale()
        settings(b, erase, "value" to SettingsItem.Action.RUN)
        assertFalse(b.get("/camera").text().contains("Erase it all?"))
    }

    @Test fun nothingComesBackAfterTenMinutes() {
        val b = stale()
        val asked = settings(b, erase, "value" to SettingsItem.Action.RUN)
        f.monoMs += 10 * 60_000
        assertFalse(b.continues(asked).text().contains("Erase it all?"))
    }

    @Test fun theBoxKeepsHowTheBrowserWasRemembered() {
        fun box(b: ManageFixture.Browser) = Regex("name=\"remember\" value=\"1\"( checked)?").find(b.post("/action/reboot", mapOf("csrf" to b.csrf())).text())!!.groupValues[1]
        assertEquals(" checked", box(stale()))
        assertEquals("", box(stale(remember = false)))
    }

    // ------------------------------------------------------------------ Remote's own Continue

    private fun ask(b: ManageFixture.Browser, next: String = ManageRemote.PATH) = b.post("/manage/ha", mapOf("next" to next, "go" to "json") + (if (ManageServer.SESSION in b.cookies) mapOf("csrf" to b.csrf()) else emptyMap()))

    @Test fun remoteStartsWithContinueAndComesBackToItself() {
        f.remoteAllowed = true
        val b = stale()
        assertTrue(b.get(ManageRemote.PATH).text().contains("data-signin=\"1\""))
        val r = ask(b)
        assertEquals(200, r.status)
        val url = JSONObject(r.text()).getString("url")
        assertTrue(url.startsWith("http://192.0.2.10:8123/auth/authorize?"))
        val state = dev.glassworks.web.HttpServer.parseQuery(url.substringAfter('?'))["state"]!!
        assertTrue(b.get("/manage/callback?code=CODE&state=$state").text().contains("0;url=/remote"))
        assertEquals("the new one in the old one's place", 1, f.sessions.list(f.haBase).size)
        assertTrue("remembered as before", f.sessions.list(f.haBase).single().remember)
        assertTrue(b.get(ManageRemote.PATH).text().contains("data-signin=\"\""))
        assertEquals(200, b.post(ManageRemote.START, mapOf("csrf" to b.csrf())).status)
    }

    @Test fun onlyASignedInPageOfThisPanelGetsTheAddress() {
        assertEquals(401, ask(f.Browser()).status)
        val b = stale()
        assertEquals("without the form token", 403, b.post("/manage/ha", mapOf("next" to "/remote", "go" to "json")).status)
        assertEquals("from another site", 403, b.post("/manage/ha", mapOf("next" to "/remote", "go" to "json", "csrf" to b.csrf()), mapOf("origin" to "http://evil.example")).status)
        assertEquals("/", safe(ask(b, next = "//evil.example/")))
    }

    private fun safe(r: dev.glassworks.web.HttpResponse): String {
        val state = dev.glassworks.web.HttpServer.parseQuery(JSONObject(r.text()).getString("url").substringAfter('?'))["state"]!!
        val b = f.Browser().also { b -> r.headers["Set-Cookie"]?.let { b.cookies[ManageServer.PRE] = it.substringAfter('=').substringBefore(';') } }
        return Regex("0;url=([^\"]*)\"").find(b.get("/manage/callback?code=CODE&state=$state").text())!!.groupValues[1]
    }

    // ------------------------------------------------------------------ Home Assistant down

    @Test fun withHomeAssistantDownThePanelsCodeIsOfferedInstead() {
        f.haAnswers = false
        val r = f.Browser().also { it.get("/") }.post("/manage/ha", mapOf("next" to "/camera", "remember" to "1"))
        assertEquals(503, r.status)
        assertNull("nobody is sent to a page that won't load", r.headers["Location"])
        assertTrue(r.text().contains("can't reach Home Assistant"))
        assertTrue(r.text().contains("formaction=\"/manage/code\"") && r.text().contains("name=\"next\" value=\"/camera\""))
        val b = stale()
        assertEquals("Remote says so on its own page", 503, ask(b).status)
        f.haAnswers = true
        assertEquals(303, f.Browser().post("/manage/ha", mapOf("next" to "/")).status)
    }

    @Test fun theCodeThenTakesTheOldSessionsPlace() {
        val b = f.Browser().also { it.signInWithHa() }
        b.post("/manage/code", mapOf("next" to "/"))
        b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        assertEquals(SignedInWith.PANEL_CODE, f.sessions.list(f.haBase).single().with)
        assertEquals("nothing is left of it in Home Assistant", listOf("REFRESH"), f.revoked)
    }

    @Test fun anAddressOffTheNetworkIsNeverAsked() {
        f.haBase = "https://example.ui.nabu.casa"
        assertEquals(409, f.Browser().post("/manage/ha", mapOf("next" to "/")).status)
        assertEquals(0, f.answersAsked)
    }
}
