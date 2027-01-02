/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.update.Optimization
import dev.glassworks.web.HttpResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Manage's forms lead: a refused one says why where it was filled in, and loading a page again never sends it again. */
class ManageFormsTest {
    private val f = ManageFixture()
    private val b = f.Browser().also { it.signInWithHa() }
    private val create = "/security/clients/create"
    private fun form(vararg more: Pair<String, String>) = mapOf("csrf" to b.csrf(), "service" to "manage-api", "name" to "Night \"script\"", *more)
    private fun token(html: String) = Regex("gwc_[A-Za-z0-9_-]+").find(html)?.value
    private fun scopes(token: String?) = (f.clients.lookup(token, f.haBase) as? ClientStore.Lookup.Ok)?.client?.scopes
    private val HttpResponse.to get() = headers["Location"]

    /** Where it goes, without which answer to show there. */
    private val HttpResponse.page get() = to?.replace(Regex("[?&]said=[A-Za-z0-9_-]{24}$"), "")

    // ------------------------------------------------------------------ Create a token

    @Test fun aRefusedTokenKeepsWhatWasTypedAndSaysWhyInItsForm() {
        val r = b.post(create, form("scope.settings" to "0"))
        assertEquals(422, r.status)
        val html = r.text()
        val card = html.substringAfter("<details class=\"mkt\" open>").substringBefore("</details>")
        assertTrue("open, with the name", "value=\"Night &quot;script&quot;\"" in card)
        assertTrue("the picked use", "value=\"manage-api\" selected" in card)
        assertTrue("why, in the form", "role=\"alert\">Pick at least one thing it may do.</p>" in card)
        assertEquals("and only there", 1, Regex("Pick at least one thing").findAll(html).count())
        assertFalse("the token that goes with the form isn't a typed value", "value=\"${b.csrf()}\" maxlength" in html)
        assertEquals(0, f.clients.list(f.haBase).size)
    }

    @Test fun aNewTokenIsFirstOnItsPageOnceAndLoadingAgainMakesNoSecond() {
        val r = b.post(create, form("scope.diagnostics" to "1"))
        assertEquals("/security", r.page)
        assertEquals("the address only names it", null, token(r.text() + r.headers))
        val page = b.follow(r)
        val html = page.text()
        val made = token(html)!!
        assertTrue("before everything else there", html.indexOf(made) < html.indexOf("Signed-in browsers"))
        assertTrue("a button that copies it", Regex("<button[^>]* data-copied=\"Copied\" hidden>Copy</button>").containsMatchIn(html))
        assertTrue("/manage/js/copy.js" in html)
        assertTrue(page.headers.getValue("Content-Security-Policy").contains("script-src 'self'"))
        assertEquals(200, f.Browser().get("/manage/js/copy.js").status)
        assertEquals("loaded again", null, token(b.follow(r).text()))
        assertEquals(null, token(b.get("/security").text()))
        assertEquals(1, f.clients.list(f.haBase).size)
        assertTrue(f.events.none { made in it })
    }

    @Test fun aNewTokenIsForItsOwnBrowserAndNotForLater() {
        val other = f.Browser(remote = "192.0.2.79").also { it.signInWithHa() }
        val r = b.post(create, form("scope.diagnostics" to "1"))
        assertEquals("another browser, with its address", null, token(other.follow(r).text()))
        assertEquals("nor another page", null, token(b.get(r.to!!.replace("/security?", "/about?")).text()))
        f.monoMs += 60_000
        assertEquals("a minute later", null, token(b.follow(r).text()))
    }

    @Test fun twoTabsEachShowTheirOwnNewToken() {
        val first = b.post(create, form("name" to "Reads only", "scope.diagnostics" to "1"))
        val second = b.post(create, form("name" to "Changes settings", "scope.diagnostics" to "1", "scope.settings" to "1"))
        assertEquals("a page that isn't either's shows none", null, token(b.get("/security").text()))
        val inFirst = token(b.follow(first).text())
        val inSecond = token(b.follow(second).text())
        assertEquals("the first tab's, which may only read", setOf(ManageScope.DIAGNOSTICS), scopes(inFirst))
        assertEquals(setOf(ManageScope.DIAGNOSTICS, ManageScope.SETTINGS), scopes(inSecond))
    }

    @Test fun aSignOutTakesItAlongAndOnlyTheLastFewWait() {
        val first = b.post(create, form("scope.diagnostics" to "1"))
        f.actionProblem = "no"
        repeat(16) { f.monoMs += 1; b.post("/action/reload", mapOf("csrf" to b.csrf())) }
        assertEquals("the oldest made room", null, token(b.follow(first).text()))
        val last = b.post(create, form("scope.diagnostics" to "1"))
        b.post("/manage/signout", mapOf("csrf" to b.csrf()))
        b.signInWithHa()
        assertEquals(null, token(b.follow(last).text()))
    }

    // ------------------------------------------------------------------ uploads

    private fun upload(path: String, field: String, body: String = "not one") = b.upload(
        "--XX\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"a\"\r\n\r\n$body\r\n--XX--\r\n".toByteArray(),
        "multipart/form-data; boundary=XX", b.csrf(), path = path)

    @Test fun aRefusedUploadGoesBackToItsPageWhichSaysWhyOnce() {
        val r = upload(ManageBackup.UPLOAD, ManageBackup.FIELD)
        assertEquals(303, r.status)
        assertEquals("back on its page", ManageBackup.PATH, r.page)
        val alert = "<p class=\"err\" role=\"alert\">"
        assertTrue(alert in b.follow(r).text())
        assertFalse("not again", alert in b.follow(r).text())
    }

    // ------------------------------------------------------------------ the secret for Home Assistant

    @Test fun theSecretIsBehindShow() {
        val html = ManagePages().addToHomeAssistant("http://192.0.2.40:8100/mcp", "home-assistant", "S3CRET")
        assertTrue(Regex("<details class=\"shw\"><summary class=\"pill sm\">.*>Show</span><span class=\"mk-c\">Hide</span></summary><span[^>]*>S3CRET</span></details>").containsMatchIn(html))
        assertEquals(1, Regex("S3CRET").findAll(html).count())
    }

    // ------------------------------------------------------------------ the Overview's and About's actions

    @Test fun anActionThatFailsSaysItsOwnReasonOnce() {
        f.actionProblem = "The panel can't reboot itself."
        val r = b.post("/action/reload", mapOf("csrf" to b.csrf()))
        assertEquals("/?done=failed", r.page)
        assertTrue("The panel can't reboot itself." in b.follow(r).text())
        assertTrue("without it, where to look", "The Log says why." in b.get("/?done=failed").text())
    }

    @Test fun optimizeThatCantStaysOnAboutAndItsLogLineIsEnglish() {
        f.optimization = Optimization.NO
        f.canOptimize = true
        b.post("/action/optimize", mapOf("csrf" to b.csrf()))
        assertTrue(f.events.any { it.endsWith(": optimize the app") })
        f.monoMs += ManageServer.CONFIRM_MS + 1
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        val r = b.post("/action/optimize", mapOf("csrf" to b.csrf()))
        assertEquals(403, r.status)
        assertTrue("<h1 class=\"ph\">About</h1>" in r.text() && "role=\"alert\"" in r.text())
    }

    // ------------------------------------------------------------------ keyboard and screen reader

    @Test fun everySwitchShowsTheKeyboardsFocus() {
        assertTrue(".sw input:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}" in ManagePages.DIALOG_CSS)
    }

    @Test fun aPageStartsWithAWayPastItsMenu() {
        val html = b.get("/security").text()
        assertTrue(html.substringAfter("<body>").startsWith("<a class=\"skip\" href=\"#main\">Skip to content</a>"))
        assertTrue("<main class=\"main\" id=\"main\"" in html)
        assertEquals("each menu has a name", 2, Regex("<nav aria-label=\"Menu\">").findAll(html).count())
        assertTrue("the page's title is its first heading", html.indexOf("<h1") < Regex("<h[2-6]").find(html)!!.range.first)
        for (id in Regex(" id=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.groupBy { it }) assertEquals(id.key, 1, id.value.size)
        val browser = Regex("aria-describedby=\"(br-[^\"]+)\"").find(html)!!.groupValues[1]
        assertTrue("which browser a Sign out is for", "<b id=\"$browser\">" in html)
    }
}
