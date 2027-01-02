/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sign-in an MCP client finds by itself: discovery, registration, the administrator's yes, tokens and their end. */
class ManageOAuthTest {
    private val f = ManageFixture().also { it.shardDiagnosticsList = listOf(mcp()) }
    private val app = f.Browser(remote = "192.0.2.88", ua = "mcp-client")
    private val callback = "http://127.0.0.1:41000/callback"
    private val verifier = "v".repeat(50)
    private val resource = "http://192.0.2.40:8100/mcp"

    private fun mcp(signIn: String? = "oauth", running: Boolean = true) = ShardDiagnostic(
        "mcp", "MCP Server", "1.1.0", enabled = true, running = running,
        snapshot = ShardDiagnostic.Snapshot(1, "ok", "listening", mapOf("listening" to "true", "port" to "8100") + (signIn?.let { mapOf("sign_in" to it) } ?: emptyMap())),
    )

    private fun HttpResponse.json() = JSONObject(text())
    private fun query(url: String) = HttpServer.parseQuery(url.substringAfter('?', ""))
    private fun enc(m: Map<String, String?>) = m.filterValues { it != null }.entries.joinToString("&") { (k, v) -> k + "=" + HttpServer.enc(v!!) }

    private fun register(vararg redirects: String = arrayOf(callback), name: String = "T3 Code") =
        app.postJson(ManageOAuth.REGISTER, JSONObject().put("client_name", name).put("redirect_uris", JSONArray(redirects.toList())).toString())

    private fun ask(id: String, scope: String? = "diagnostics settings", redirect: String = callback, vararg more: Pair<String, String?>) =
        ManageOAuth.AUTHORIZE + "?" + enc(mapOf("response_type" to "code", "client_id" to id, "redirect_uri" to redirect, "state" to "S1",
            "code_challenge" to HaSignIn.challenge(verifier), "code_challenge_method" to "S256", "scope" to scope, "resource" to resource) + more)

    private fun admin() = f.Browser().also { it.signInWithHa() }

    /** [b] says yes on the page it lands on; the address the browser goes back to. */
    private fun connect(b: ManageFixture.Browser, authorize: String, vararg scopes: String = arrayOf("diagnostics")): String {
        val page = b.get(authorize).headers["Location"]!!
        val r = b.post(ManageOAuth.APPROVE, mapOf("csrf" to b.csrf(), "request" to query(page)["request"]!!, "answer" to "connect") + scopes.associate { "scope.$it" to "1" })
        assertEquals(r.text(), 200, r.status)
        return Regex("class=\"btn\" href=\"([^\"]+)\"").find(r.text())!!.groupValues[1].replace("&amp;", "&")
    }

    private fun token(form: Map<String, String>) = app.post(ManageOAuth.TOKEN, form, emptyMap())
    private fun swap(id: String, code: String, verifier: String = this.verifier, redirect: String = callback, more: Map<String, String> = emptyMap()) =
        token(mapOf("grant_type" to "authorization_code", "client_id" to id, "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier, "resource" to resource) + more)
    private fun renew(id: String, refresh: String) = token(mapOf("grant_type" to "refresh_token", "client_id" to id, "refresh_token" to refresh))

    /** As the shard asks Core, over loopback. */
    private fun self(token: String, service: String = "mcp") = f.Browser(host = "127.0.0.1:8099", remote = "127.0.0.1")
        .get(ManageApi.CLIENTS_SELF, mapOf("authorization" to "Bearer $token", ManageApi.SERVICE_HEADER to service))

    private fun signedIn(b: ManageFixture.Browser = admin(), id: String = register().json().getString("client_id")): Pair<String, JSONObject> =
        id to swap(id, query(connect(b, ask(id)))["code"]!!).json()

    @Test fun aClientFindsRegistersSignsInAndGetsItsToken() {
        val meta = app.get(ManageOAuth.METADATA).json()
        val base = "http://192.0.2.40:8099"
        assertEquals(base, meta.getString("issuer"))
        assertEquals(base + ManageOAuth.AUTHORIZE, meta.getString("authorization_endpoint"))
        assertEquals(base + ManageOAuth.TOKEN, meta.getString("token_endpoint"))
        assertEquals(base + ManageOAuth.REGISTER, meta.getString("registration_endpoint"))
        assertEquals("[\"S256\"]", meta.getJSONArray("code_challenge_methods_supported").toString())

        val registered = register()
        assertEquals(201, registered.status)
        val id = registered.json().getString("client_id")
        val back = connect(admin(), ask(id))
        assertTrue(back, back.startsWith("$callback?"))
        assertEquals("S1", query(back)["state"])
        assertEquals(base, query(back)["iss"])

        val t = swap(id, query(back)["code"]!!)
        assertEquals("no-store", t.headers["Cache-Control"])
        val got = t.json()
        assertEquals(3600, got.getInt("expires_in"))
        assertEquals("only what was ticked", "diagnostics", got.getString("scope"))
        val self = self(got.getString("access_token"))
        assertEquals(200, self.status)
        assertEquals("[\"diagnostics\"]", self.json().getJSONObject("auth").getJSONArray("scopes").toString())
        assertNotEquals("not for the Manage API", 200, self(got.getString("access_token"), "manage-api").status)
        val secrets = listOf(got.getString("access_token"), got.getString("refresh_token"), query(back)["code"]!!)
        val stored = java.io.File(f.dir, "clients.json").readText()
        for (s in secrets) assertTrue("in no file and no log", !stored.contains(s) && f.events.none { s in it })
    }

    @Test fun theBrowserSignsInFirstAndComesBackToTheQuestion() {
        val id = register().json().getString("client_id")
        val b = f.Browser()
        val page = b.get(ask(id)).headers["Location"]!!
        val signIn = b.get("$page&${ManageServer.RELOADED}=1")
        assertTrue(signIn.text().contains("action=\"/manage/ha\"") && signIn.text().contains("name=\"next\" value=\"$page\""))
        assertTrue(b.signInWithHa(next = page).text().contains("url=$page"))
        val question = b.get(page).text()
        assertTrue(question.contains("Connect T3 Code?") && question.contains("you go back to this computer"))
        assertTrue("reading is ticked", question.contains("name=\"scope.diagnostics\" value=\"1\" checked"))
        assertTrue("changing isn't", question.contains("name=\"scope.settings\" value=\"1\">"))
        assertFalse("nothing it didn't ask for", question.contains("scope.screen"))
    }

    @Test fun onlyAnAdministratorHomeAssistantStillKnowsLetsAnAppIn() {
        val id = register().json().getString("client_id")
        val b = admin()
        val request = query(b.get(ask(id)).headers["Location"]!!)["request"]!!
        fun yes(who: ManageFixture.Browser, form: Map<String, String> = emptyMap()) =
            who.post(ManageOAuth.APPROVE, mapOf("csrf" to who.csrf(), "request" to request, "answer" to "connect", "scope.diagnostics" to "1") + form)
        val code = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", false, f.haBase).first }
        assertEquals("the panel's code isn't enough", 403, yes(code).status)
        assertEquals("another site's form", 403, yes(b, mapOf("csrf" to "x")).status)
        assertEquals(403, b.post(ManageOAuth.APPROVE, mapOf("csrf" to b.csrf(), "request" to request, "answer" to "connect"), mapOf("origin" to "http://evil.example")).status)
        assertEquals("nothing ticked", 422, b.post(ManageOAuth.APPROVE, mapOf("csrf" to b.csrf(), "request" to request, "answer" to "connect")).status)
        f.user = HaUser("Alex", isAdmin = false)
        assertEquals("demoted since", 403, yes(b).status)
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }

    @Test fun moreThanTheAppAskedForIsNeverGranted() {
        val id = register().json().getString("client_id")
        val back = connect(admin(), ask(id, scope = "diagnostics nonsense"), "diagnostics", "software")
        assertEquals("diagnostics", swap(id, query(back)["code"]!!).json().getString("scope"))
    }

    @Test fun anAppThatNamesNoScopeLeavesItToTheAdministrator() {
        val b = admin()
        val id = register().json().getString("client_id")
        val page = b.get(b.get(ask(id, scope = null)).headers["Location"]!!).text()
        for (s in ManageScope.entries) assertTrue(s.wire, page.contains("name=\"scope.${s.wire}\""))
        assertEquals("only reading is ticked", 1, Regex(" checked").findAll(page.substringAfter("<form")).count())
        val back = connect(b, ask(id, scope = null), "diagnostics", "actions")
        assertEquals("actions diagnostics", swap(id, query(back)["code"]!!).json().getString("scope"))
    }

    @Test fun onlyReadingIsEverTicked() {
        val b = admin()
        val id = register().json().getString("client_id")
        fun page(scope: String) = b.get(b.get(ask(id, scope = scope)).headers["Location"]!!).text().substringAfter("<form")
        val one = page("software")
        assertTrue(one.contains("name=\"scope.software\"") && !one.contains("name=\"scope.diagnostics\"") && !one.contains(" checked"))
        val unknown = page("openid profile")
        for (s in ManageScope.entries) assertTrue(s.wire, unknown.contains("name=\"scope.${s.wire}\""))
        assertEquals(1, Regex(" checked").findAll(unknown).count())
    }

    @Test fun theQuestionSaysWhereTheAppReallyIs() {
        val b = admin()
        fun page(redirect: String) = b.get(b.get(ask(register(redirect).json().getString("client_id"), redirect = redirect)).headers["Location"]!!).text()
        assertTrue(page("HTTPS://evil.example/cb").contains("evil.example"))
        val own = page("evilapp://localhost/steal")
        assertTrue(own.contains("evilapp") && !own.contains("this computer"))
        assertTrue(page(callback).contains("this computer"))
    }

    @Test fun anAppWithoutANameIsCalledByItsAddress() {
        val r = app.postJson(ManageOAuth.REGISTER, JSONObject().put("client_name", JSONObject.NULL).put("redirect_uris", JSONArray(listOf("https://" + "a".repeat(60) + ".example.org/cb"))).toString())
        assertEquals(201, r.status)
        assertEquals("a".repeat(60) + ".exa", r.json().getString("client_name"))
    }

    @Test fun aNoGoesBackToTheApp() {
        val id = register().json().getString("client_id")
        val b = admin()
        val request = query(b.get(ask(id)).headers["Location"]!!)["request"]!!
        val r = b.post(ManageOAuth.APPROVE, mapOf("csrf" to b.csrf(), "request" to request, "answer" to "cancel"))
        assertTrue(r.text().contains("error=access_denied"))
        assertEquals("answered once", 404, b.get("${ManageOAuth.APPROVE}?request=$request").status)
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }

    @Test fun aCodeWorksOnceForItsAppItsAddressAndItsVerifier() {
        val b = admin()
        val id = register().json().getString("client_id")
        fun code() = query(connect(b, ask(id)))["code"]!!
        assertEquals(400, swap(id, code(), verifier = "w".repeat(50)).status)
        assertEquals(400, swap(id, code(), redirect = "http://127.0.0.1:41001/callback").status)
        assertEquals("another app", 400, swap(register(name = "Other").json().getString("client_id"), code()).status)
        val late = code()
        f.monoMs += 10 * 60_000 + 1
        assertEquals("ten minutes at most", 400, swap(id, late).status)
        val c = code()
        val access = swap(id, c).json().getString("access_token")
        assertEquals(200, self(access).status)
        assertEquals("twice", 400, swap(id, c).status)
        assertEquals("and the first one is over", 401, self(access).status)
    }

    @Test fun nothingIsSentToAnAddressTheAppDidntRegister() {
        val id = register().json().getString("client_id")
        for (bad in listOf("https://evil.example/callback", "http://127.0.0.1:41000/other", "http://localhost:41000/callback", "http://127.0.0.1:41000/callback?x=1")) {
            val r = admin().get(ask(id, redirect = bad))
            assertEquals(bad, 400, r.status)
            assertNull(r.headers["Location"])
        }
        assertEquals("another free port is fine (RFC 8252)", 303, app.get(ask(id, redirect = "http://127.0.0.1:52222/callback")).status)
        assertEquals("a made-up app", 400, app.get(ask(id.dropLast(1) + if (id.endsWith("0")) "1" else "0")).status)
    }

    @Test fun onlyAddressesAnAppCanOwnAreRegistered() {
        for (bad in listOf("http://evil.example/cb", "javascript:alert(1)", "data:text/html,x", "/callback", "https://a.example/cb#x", "https://u:p@a.example/cb", "file:///etc", "intent://x", ""))
            assertEquals(bad, 400, register(bad).status)
        for (ok in listOf("https://claude.ai/api/mcp/auth_callback", "cursor://anysphere.cursor-mcp/oauth/callback", "http://localhost:3000/cb", "http://[::1]:3000/cb"))
            assertEquals(ok, 201, register(ok).status)
    }

    @Test fun aBadRequestIsAnsweredAtTheApp() {
        val id = register().json().getString("client_id")
        fun error(vararg more: Pair<String, String?>) = query(app.get(ask(id, more = more)).headers["Location"]!!)["error"]
        assertEquals("unsupported_response_type", error("response_type" to "token"))
        assertEquals("invalid_request", error("code_challenge" to null))
        assertEquals("invalid_request", error("code_challenge_method" to "plain"))
        assertEquals("a token for another server", "invalid_target", error("resource" to "http://192.0.2.99:8100/mcp"))
        assertEquals("another server on this panel", "invalid_target", error("resource" to "http://192.0.2.40:8099/mcp"))
    }

    @Test fun aRenewalGivesNewTokensAndAStolenOldOneEndsIt() {
        val (id, first) = signedIn()
        f.now += ClientStore.ACCESS_TTL_MS
        assertEquals("token_expired", self(first.getString("access_token")).json().getString("code"))
        val second = renew(id, first.getString("refresh_token")).json()
        assertEquals(200, self(second.getString("access_token")).status)
        assertEquals("one client on Security throughout", 1, f.clients.list(f.haBase).size)
        // Another window of the app, or an answer that got lost: the old one works a moment longer.
        assertEquals("and gets the same new one", second.getString("refresh_token"), renew(id, first.getString("refresh_token")).json().getString("refresh_token"))
        assertEquals("another app can't use it", 400, renew(register(name = "Other").json().getString("client_id"), second.getString("refresh_token")).status)
        f.now += ClientStore.REUSE_MS
        assertEquals(400, renew(id, first.getString("refresh_token")).status)
        assertEquals("used again later: everything is revoked", 401, self(second.getString("access_token")).status)
        assertEquals(400, renew(id, second.getString("refresh_token")).status)
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }

    @Test fun renewingAStolenTokenOverAndOverCantHideIt() {
        val (id, first) = signedIn()
        val mine = renew(id, first.getString("refresh_token")).json()
        var theirs = renew(id, first.getString("refresh_token")).json()
        repeat(20) { theirs = renew(id, theirs.getString("refresh_token")).json() }
        assertEquals("the real app's token was pushed out", 400, renew(id, mine.getString("refresh_token")).status)
        assertEquals("so everything is revoked", 401, self(theirs.getString("access_token")).status)
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }

    @Test fun aThiefCantGoOnRenewingBesideTheApp() {
        val (id, first) = signedIn()
        val mine = renew(id, first.getString("refresh_token")).json()
        f.now += 5_000
        val theirs = renew(id, first.getString("refresh_token")).json()
        f.now += ClientStore.ACCESS_TTL_MS
        val later = renew(id, mine.getString("refresh_token")).json()
        assertEquals("the app goes on", 200, self(later.getString("access_token")).status)
        f.now += ClientStore.REUSE_MS
        assertEquals(400, renew(id, theirs.getString("refresh_token")).status)
        assertEquals("used by two, so it's revoked", 401, self(later.getString("access_token")).status)
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }

    @Test fun windowsThatRenewAtOnceGoOnForDays() {
        val (id, t) = signedIn()
        var one = t.getString("refresh_token")
        repeat(30) {
            f.now += ClientStore.ACCESS_TTL_MS
            f.monoMs += ClientStore.ACCESS_TTL_MS
            val (a, b) = List(2) { renew(id, one).also { r -> assertEquals(r.text(), 200, r.status) }.json() }
            for (w in listOf(a, b)) assertEquals(200, self(w.getString("access_token")).status)
            assertEquals("whichever they save last is good", a.getString("refresh_token"), b.getString("refresh_token"))
            one = b.getString("refresh_token")
        }
        assertEquals(1, f.clients.list(f.haBase).size)
    }

    @Test fun aRenewalThatCouldntBeSavedChangesNothing() {
        val (id, t) = signedIn()
        val blocked = java.io.File(f.dir, "clients.json.tmp").apply { assertTrue(mkdirs()) }
        assertEquals(500, renew(id, t.getString("refresh_token")).status)
        assertTrue(blocked.delete())
        f.now += ClientStore.REUSE_MS
        val next = renew(id, t.getString("refresh_token"))
        assertEquals("the old one is still the newest", 200, next.status)
        f.now += ClientStore.REUSE_MS
        assertEquals(200, renew(id, next.json().getString("refresh_token")).status)
    }

    @Test fun aSignInThatCouldntBeSavedLeavesTheOneBeforeItAlone() {
        val b = admin()
        val (id, t) = signedIn(b)
        val next = renew(id, t.getString("refresh_token")).json().getString("refresh_token")
        val code = query(connect(b, ask(id)))["code"]!!
        val blocked = java.io.File(f.dir, "clients.json.tmp").apply { assertTrue(mkdirs()) }
        assertEquals(500, swap(id, code).status)
        assertTrue(blocked.delete())
        assertEquals("a second window still gets the same newest token", next, renew(id, t.getString("refresh_token")).json().getString("refresh_token"))
    }

    @Test fun anAnswerLostAsTheAppRestartsCanBeAskedForAgain() {
        val (id, t) = signedIn()
        assertEquals(200, renew(id, t.getString("refresh_token")).status)
        val g = ManageFixture(dir = f.dir)
        g.shardDiagnosticsList = f.shardDiagnosticsList
        fun again(refresh: String) = g.Browser().post(ManageOAuth.TOKEN, mapOf("grant_type" to "refresh_token", "client_id" to id, "refresh_token" to refresh), emptyMap())
        val next = again(t.getString("refresh_token"))
        assertEquals(next.text(), 200, next.status)
        g.now += ClientStore.ACCESS_TTL_MS
        assertEquals(200, again(next.json().getString("refresh_token")).status)
    }

    @Test fun itsSignInOutlivesARestart() {
        val (id, t) = signedIn()
        val g = ManageFixture(dir = f.dir)
        g.shardDiagnosticsList = f.shardDiagnosticsList
        val again = g.Browser().post(ManageOAuth.TOKEN, mapOf("grant_type" to "refresh_token", "client_id" to id, "refresh_token" to t.getString("refresh_token")), emptyMap())
        assertEquals(again.text(), 200, again.status)
    }

    @Test fun revokingOnSecurityEndsAccessAndRenewal() {
        val b = admin()
        val (id, t) = signedIn(b)
        val client = f.clients.list(f.haBase).single()
        assertTrue(b.get("/security").text().contains("T3 Code"))
        assertEquals(303, b.post("/security/clients/revoke", mapOf("csrf" to b.csrf(), "id" to client.id)).status)
        assertEquals("token_revoked", self(t.getString("access_token")).json().getString("code"))
        assertEquals(400, renew(id, t.getString("refresh_token")).status)
    }

    @Test fun twoComputersWithTheSameAppAreTwoClients() {
        val (_, one) = signedIn()
        val (_, two) = signedIn()
        assertEquals(2, f.clients.list(f.haBase).size)
        for (t in listOf(one, two)) assertEquals(200, self(t.getString("access_token")).status)
    }

    @Test fun aResetForgetsAppsToo() {
        val (id, t) = signedIn()
        f.server.signOutAll()
        assertEquals("unknown now", 401, renew(id, t.getString("refresh_token")).status)
        assertEquals(400, app.get(ask(id)).status)
    }

    @Test fun withoutTheShardThereIsNoSignIn() {
        for (list in listOf(emptyList(), listOf(mcp(signIn = null)), listOf(mcp(running = false)))) {
            f.shardDiagnosticsList = list
            assertEquals(404, app.get(ManageOAuth.METADATA).status)
            assertEquals(404, register().status)
        }
    }

    @Test fun registeringTooOftenWaits() {
        repeat(20) { assertEquals(201, register().status) }
        val r = register()
        assertEquals(429, r.status)
        assertNotNull(r.headers["Retry-After"])
    }

    // ------------------------------------------------------------------ Home Assistant's own MCP integration

    private fun shardPage(b: ManageFixture.Browser): String {
        f.status = PanelStatus(name = f.status.name, frame = f.status.frame, version = f.status.version, uptimeMs = 0, haBase = f.status.haBase, tiles = emptyList(), panes = emptyList(),
            sections = listOf(dev.glassworks.pane.SettingsSection("shard_mcp", "MCP Server", emptyList())), about = emptyList())
        return b.get("/shard_mcp").text()
    }

    @Test fun homeAssistantConnectsWithWhatItsCardSays() {
        val b = admin()
        val card = shardPage(b)
        assertTrue(card.contains("Add to Home Assistant") && card.contains(resource) && card.contains("domain=mcp"))
        val secret = Regex(">([0-9a-f]{64})<").find(card)!!.groupValues[1]
        val my = "https://my.home-assistant.io/redirect/oauth"
        val back = connect(b, ask(ManageOAuth.HOME_ASSISTANT, redirect = my))
        assertTrue(back.startsWith(my))
        val code = query(back)["code"]!!
        f.monoMs += 9 * 60_000 // My Home Assistant asks for Home Assistant's address, then whether to link the account
        assertEquals("without the secret", 401, swap(ManageOAuth.HOME_ASSISTANT, code, redirect = my).status)
        assertEquals(200, swap(ManageOAuth.HOME_ASSISTANT, code, redirect = my, more = mapOf("client_secret" to secret)).status)
        assertEquals("its own callback, without My Home Assistant", 303, b.get(ask(ManageOAuth.HOME_ASSISTANT, redirect = "http://192.0.2.10:8123/auth/external/callback")).status)
        assertEquals(400, b.get(ask(ManageOAuth.HOME_ASSISTANT, redirect = "http://192.0.2.66:8123/auth/external/callback")).status)
    }

    @Test fun itsCardShowsTheAddressTheBrowserUses() {
        f.hosts = linkedSetOf("192.0.2.129") + f.hosts
        assertTrue(shardPage(admin()).contains(resource))
        val byName = f.Browser(host = "glassworks-panel.local:8099").also { it.signInWithHa() }
        assertTrue("one of its own otherwise", shardPage(byName).contains("http://192.0.2.129:8100/mcp"))
    }

    @Test fun theSecretIsForAnAdministratorOnly() {
        val code = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", false, f.haBase).first }
        val page = shardPage(code)
        assertTrue(page.contains("Sign in with Home Assistant to see the client secret."))
        assertFalse(Regex(">[0-9a-f]{64}<").containsMatchIn(page))
        assertFalse(page.contains("Create a token"))
    }

    // ------------------------------------------------------------------ Create a token

    @Test fun aTokenIsMadeOnTheMcpPageAndShownOnce() {
        val b = admin()
        assertTrue(shardPage(b).contains("Create a token"))
        val form = mapOf("csrf" to b.csrf(), "from" to "mcp", "service" to "mcp", "name" to "Script", "scope.diagnostics" to "1")
        val made = b.follow(b.post("/security/clients/create", form))
        assertEquals(200, made.status)
        assertTrue("on the page it was asked from", made.text().contains("Add to Home Assistant"))
        val token = Regex("gwc_[A-Za-z0-9_-]+").find(made.text())!!.value
        assertEquals(200, self(token).status)
        assertFalse(b.get("/shard_mcp").text().contains(token))
        assertTrue(f.events.none { token in it })
        assertEquals("no name", 422, b.post("/security/clients/create", form + ("name" to " ")).status)
        assertEquals("nothing ticked", 422, b.post("/security/clients/create", form - "scope.diagnostics").status)
        assertEquals("an unknown service", 422, b.post("/security/clients/create", form + ("service" to "other")).status)
        f.user = HaUser("Alex", isAdmin = false)
        assertEquals(403, b.post("/security/clients/create", form).status)
        assertEquals(1, f.clients.list(f.haBase).size)
    }

    @Test fun securityMakesOneForTheManageApiToo() {
        val b = admin()
        val made = b.follow(b.post("/security/clients/create", mapOf("csrf" to b.csrf(), "service" to "manage-api", "name" to "Script", "scope.diagnostics" to "1")))
        val token = Regex("gwc_[A-Za-z0-9_-]+").find(made.text())!!.value
        assertTrue(made.text().contains("Signed-in browsers"))
        assertEquals(200, self(token, "manage-api").status)
    }

    @Test fun theTicksComeBackAfterContinueAndNothingConnectsByItself() {
        val b = admin()
        val page = b.get(ask(register().json().getString("client_id"))).headers["Location"]!!
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf()))
        val asked = b.post(ManageOAuth.APPROVE, mapOf("csrf" to b.csrf(), "request" to query(page)["request"]!!, "answer" to "connect", "scope.settings" to "1"))
        assertEquals(403, asked.status)
        b.signInWithHa(next = page)
        val again = b.get(page).text()
        assertTrue(again.contains("name=\"scope.settings\" value=\"1\" checked"))
        assertTrue(again.contains("name=\"scope.diagnostics\" value=\"1\">"))
        assertTrue(f.clients.list(f.haBase).isEmpty())
    }
}
