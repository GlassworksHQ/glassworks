/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.auth.SignInServer.Request
import dev.glassworks.auth.SignInServer.Response
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.HttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.FutureTask
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real QR redirect, save, browser proof and form, with both HA transports under the test's control. */
class PanelApprovalTest {
    private class Home {
        val ours = "ab".repeat(6)
        val other = "cd".repeat(6)
        val panel = PanelFlow.Panel("192.0.2.10", 6053, ours, "Hall panel")
        var site = PanelApproval.Site(panel, 1, "http://homeassistant.local:8123")
        val host = site.host
        var name = "Harbour House"
        var admin: Boolean? = true
        var online = true
        var existing: String? = null
        var discoveries = listOf("found" to ours)
        var discoveryStep = "discovery_confirm"
        var first = "user"
        var answer = "create_entry"
        var accepted: String? = null
        var nullUniqueId = false
        var registryDelay = 0
        var onDiscovery = {}
        var afterStart = {}
        var afterAccept = {}
        var identity = ours
        val writes = mutableListOf<String>()
        val reads = mutableListOf<String>()
        var submitted: JSONObject? = null

        private fun entry(id: String) = JSONObject().put("domain", "esphome").put("source", "user")
            .put("title", "Garden <light>").put("entry_id", id)
            .apply { if (nullUniqueId) put("unique_id", JSONObject.NULL) }

        private fun result(type: String): Any = when (type) {
            "auth/current_user" -> JSONObject().put("is_admin", admin)
            "get_config" -> JSONObject().put("location_name", name)
            "config_entries/get" -> JSONArray().apply {
                existing?.let { put(entry("old")) }
                accepted?.let { put(entry("new")) }
            }
            "config/device_registry/list" -> JSONArray().apply {
                fun device(id: String, mac: String) = JSONObject().put("config_entries", JSONArray().put(id))
                    .put("connections", JSONArray().put(JSONArray().put("mac").put(mac.chunked(2).joinToString(":").uppercase())))
                existing?.let { put(device("old", it)) }
                accepted?.let { if (registryDelay-- <= 0) put(device("new", it)) }
            }
            "config_entries/flow/progress" -> JSONArray().apply {
                for ((id, mac) in discoveries) put(JSONObject().put("flow_id", id).put("handler", "esphome")
                    .put("context", JSONObject().put("source", "zeroconf").put("unique_id", mac)
                        .put("title_placeholders", JSONObject().put("name", panel.name))))
            }
            else -> error(type)
        }

        private fun socket() = object : HaSocket {
            var reply = """{"type":"auth_required"}"""
            override fun send(text: String) {
                val q = JSONObject(text)
                val type = q.getString("type")
                reads += type
                reply = if (type == "auth") """{"type":"auth_ok"}""" else
                    JSONObject().put("type", "result").put("id", q.getInt("id")).put("success", true).put("result", result(type)).toString()
            }
            override fun receive() = reply.takeIf { online }
            override fun close() {}
        }

        private fun rest(method: String, url: String, body: JSONObject?): JSONObject {
            val path = url.removePrefix(site.base + "/api/config/config_entries/flow")
            if (method == "GET") reads += path else writes += "$method$path"
            fun form(id: String, step: String) = JSONObject().put("flow_id", id).put("handler", "esphome")
                .put("type", "form").put("step_id", step)
            return when ("$method$path") {
                "GET/found" -> form("found", discoveryStep).also { onDiscovery() }
                "POST" -> {
                    check(body?.length() == 1 && body.getString("handler") == "esphome")
                    afterStart()
                    form("mine", first)
                }
                "POST/mine" -> {
                    submitted = body
                    val reply = form("mine", answer)
                    if (answer == "create_entry") {
                        accepted = identity
                        afterAccept()
                        reply.put("type", answer).put("result", entry("new"))
                    } else if (answer == "abort") reply.put("type", answer)
                    reply
                }
                "DELETE/mine" -> JSONObject()
                else -> error(path)
            }
        }

        var epoch = 1L
        var now = 0L
        var waiting = true
        var changes = 0
        var screen: PanelApproval.Window? = PanelApproval.Window { changes++ }
        var stored: StoredAuth? = null
        val queue = mutableListOf<() -> Unit>()
        val gate = PanelApproval({ site }, { screen }, { epoch }, { it == stored }, { waiting },
            { location, _, current, pending ->
                PanelFlow(location.base, "", current, pending, { socket() }, { method, url, _, body -> rest(method, url, body) })
            }, { now }, { queue.add(it) })
        private val poster = object : HttpPoster {
            override fun postForm(url: String, body: String) = 200 to
                """{"access_token":"fixture","token_type":"Bearer","refresh_token":"fixture","expires_in":1800}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val server = SignInServer(0, { site.base }, HaTokenClient(poster), { auth, _ -> stored = auth }, bindAddress = loopback,
            signedIn = { stored != null }, onScreen = { "abcdef" }).also { it.approval = gate }
        private val headers = mapOf("host" to host)
        fun begin(code: String = "abcdef") = server.handle(Request("GET", SignInServer.CONTINUE, mapOf("c" to code), headers))
        fun callback(start: Response, browser: Response = start): Response {
            val state = OAuth.parseQuery(URI(start.headers.getValue("Location")).rawQuery).getValue("state")
            val cookie = browser.headers["Set-Cookie"].orEmpty().substringBefore(';')
            return server.handle(Request("GET", "/callback", mapOf("state" to state, "code" to "test"), headers + ("cookie" to cookie)))
        }

        var cookie = ""
        var nonce = ""
        fun login() {
            val first = begin()
            assertTrue(first.headers.getValue("Set-Cookie").contains("HttpOnly; SameSite=Lax"))
            val next = callback(first)
            val set = next.headers.getValue("Set-Cookie")
            assertTrue(set.contains("HttpOnly; SameSite=Strict"))
            cookie = set.substringBefore(';')
            assertFalse(String(next.body).contains(cookie.substringAfter('=')))
        }
        fun request(method: String = "GET", body: String = "", extra: Map<String, String> = emptyMap(), query: Map<String, String> = emptyMap()) =
            server.handle(Request(method, PanelApproval.PATH, query, headers + mapOf("cookie" to cookie,
                "origin" to "http://$host", "content-type" to "application/x-www-form-urlencoded") + extra, body = body.toByteArray()))
        fun html() = String(request().body)
        fun runJob() = queue.removeAt(0).invoke()
        fun checkOffer(): String {
            login()
            assertTrue(request().headers.containsKey("Refresh"))
            assertTrue(queue.isEmpty())
            screen!!.atSteps = true
            repeat(2) { request() }
            assertEquals(1, queue.size)
            runJob()
            assertTrue(writes.isEmpty())
            return html()
        }
        fun offer() {
            val page = checkOffer()
            assertTrue(page.contains("<h1>Add this panel?</h1>") && page.contains(panel.name) && page.contains("Do this later"))
            nonce = Regex("""name="nonce" value="([^"]+)"""").find(page)!!.groupValues[1]
        }
        fun tap(action: String = "add", extra: Map<String, String> = emptyMap()) = request("POST", "nonce=$nonce&action=$action", extra).status
        fun add(repeatStatus: Int = 303) {
            assertEquals(303, tap())
            assertTrue(html().contains("Adding this panel"))
            runJob()
            assertEquals(repeatStatus, tap())
            assertTrue(queue.isEmpty())
        }
    }

    private fun Home.assertSignedInOnly(response: Response) {
        val ordinary = Home().run { callback(begin("stale")) }
        assertEquals(200, response.status)
        assertEquals(ordinary.headers, response.headers)
        assertTrue(response.body.contentEquals(ordinary.body))
        assertEquals(403, tap())
        assertTrue(queue.isEmpty() && writes.isEmpty())
    }

    @Test fun aPanelAlreadyKnownAtSignInGetsNoGrant() = with(Home()) {
        waiting = false
        val response = callback(begin())
        assertTrue(stored != null)
        assertFalse(response.headers.containsKey("Set-Cookie"))
        assertSignedInOnly(response)
        assertEquals(403, request().status)
    }

    @Test fun finishingBeforeTheStepsDoesNotStartTheCheck() = with(Home()) {
        login()
        assertTrue(request().headers.containsKey("Refresh"))
        waiting = false
        screen = null
        assertSignedInOnly(request())
        assertTrue(reads.isEmpty())
    }

    @Test fun finishingDuringAnEmptyDiscoveryCheckShowsTheSignedInPage() = with(Home()) {
        discoveryStep = "authenticate"
        onDiscovery = { waiting = false }
        checkOffer()
        assertTrue("/found" in reads)
        assertSignedInOnly(request())
    }

    @Test fun skippingOnThePanelRetiresTheOffer() = with(Home()) {
        offer()
        waiting = false
        screen = null
        assertSignedInOnly(request())
    }

    @Test fun aRefreshWhileTheCheckIsRunningRetiresEvenALateOffer() = with(Home()) {
        var refreshed: Response? = null
        onDiscovery = {
            waiting = false
            refreshed = request()
            waiting = true
        }
        checkOffer()
        assertSignedInOnly(requireNotNull(refreshed))
        assertSignedInOnly(request())
    }

    @Test fun onlyTheBrowserThatStartedTheWinningAttemptGetsAnInvitation() {
        Home().apply {
            val first = begin()
            val second = begin()
            assertFalse(callback(first, second).headers.containsKey("Set-Cookie"))
            assertTrue(stored != null)
            assertEquals(409, callback(second).status)
            assertEquals(403, request().status)
        }
        Home().apply { assertFalse(callback(begin("stale")).headers.containsKey("Set-Cookie")) }
        Home().apply {
            val start = begin()
            screen = PanelApproval.Window {}
            assertFalse(callback(start).headers.containsKey("Set-Cookie"))
        }
    }

    @Test fun reloadsOtherBrowsersOtherOriginsAndAlteredFormsCannotAdd() = with(Home()) {
        offer()
        repeat(2) { assertEquals(200, request().status) }
        assertEquals("DENY", request().headers["X-Frame-Options"])
        assertEquals("no-store", request().headers["Cache-Control"])
        for ((header, value) in listOf("cookie" to "", "cookie" to "$cookie; $cookie", "host" to "192.0.2.80",
            "origin" to "", "origin" to "https://$host", "content-type" to "application/json")) {
            assertEquals(403, tap(extra = mapOf(header to value)))
        }
        assertEquals(403, request("POST", "nonce=$nonce&action=add", query = mapOf("address" to "192.0.2.80")).status)
        assertEquals(403, tap("add&host=192.0.2.80"))
        assertEquals(403, request("POST", "nonce=wrong&action=add").status)
        assertEquals(303, tap("later"))
        assertEquals(403, tap("later"))
        assertEquals(403, tap())
        assertTrue(queue.isEmpty() && writes.isEmpty())
    }

    @Test fun concurrentTapsAndReloadsWriteOnlyOnce() = with(Home()) {
        offer()
        val taps = List(2) { FutureTask { tap() } }
        taps.forEach { Thread(it).start() }
        assertEquals(listOf(303, 303), taps.map { it.get() })
        assertEquals(403, tap("later"))
        assertEquals(403, tap(extra = mapOf("origin" to "")))
        assertEquals(403, tap(extra = mapOf("cookie" to "")))
        assertEquals(403, request("POST", "nonce=wrong&action=add").status)
        repeat(2) { assertTrue(html().contains("Adding this panel")) }
        assertEquals(1, queue.size)
        assertTrue(screen!!.notice is PanelApproval.Notice.Working)
        runJob()
        assertTrue(html().contains("Panel added"))
        assertEquals(303, tap())
        assertEquals(403, tap("later"))
        assertEquals(403, tap(extra = mapOf("origin" to "")))
        assertEquals(403, tap(extra = mapOf("cookie" to "")))
        assertEquals(403, request("POST", "nonce=wrong&action=add").status)
        assertTrue(queue.isEmpty())
        assertTrue(html().contains("Panel added"))
        assertEquals(listOf("POST", "POST/mine"), writes)
        assertEquals(2, submitted!!.length())
        assertEquals(panel.address, submitted!!.getString("host"))
        assertEquals(panel.port, submitted!!.getInt("port"))
        assertEquals(null, screen!!.notice)
    }

    @Test fun theServerReadsTheFormAndRedirectsToACleanGet() = with(Home()) {
        offer()
        server.start()
        try {
            // Keep the panel's Host and Origin while sending the form only to the local test server.
            val client = HttpClient(HappyEyeballs({ listOf(loopback) }) { socket, _, timeout ->
                socket.connect(InetSocketAddress("127.0.0.1", server.localPort), timeout)
            })
            val reply = client.request("POST", "http://$host${PanelApproval.PATH}",
                mapOf("Origin" to "http://$host", "Cookie" to cookie, "Content-Type" to "application/x-www-form-urlencoded"),
                "nonce=$nonce&action=add".toByteArray(), withinMs = 5_000)
            assertEquals(303, reply.status)
            assertFalse(reply.tooLarge)
            val location = reply.header("Location")
            for (part in listOfNotNull(location, reply.header("Set-Cookie"), String(reply.body))) {
                assertFalse(part.contains(nonce) || part.contains(cookie.substringAfter('=')))
            }
            assertEquals(PanelApproval.PATH, location)
            runJob()
            assertTrue(html().contains("Panel added"))
        } finally {
            server.stop()
        }
    }

    @Test fun noAdminNoDiscoveryAmbiguousDiscoveryAndExistingEntryLeaveOnlyTheSteps() {
        for (change in listOf<Home.() -> Unit>({ admin = false }, { admin = null }, { existing = ours }, { online = false },
            { discoveries = emptyList() }, { discoveries = listOf("other" to other) }, { discoveries += "twin" to ours },
            { discoveryStep = "authenticate" })) Home().apply {
            change()
            assertFalse(checkOffer().contains("<form"))
            assertEquals(403, tap())
            assertTrue(writes.isEmpty())
        }
    }

    @Test fun checksAgainAfterTheTap() {
        for (change in listOf<Home.() -> Unit>({ admin = false }, { existing = ours }, { online = false }, { name = "Another house" },
            { discoveries = listOf("replaced" to ours) }, { discoveries += "twin" to ours }, { discoveryStep = "user" })) Home().apply {
            offer()
            change()
            add()
            assertTrue(writes.isEmpty())
            assertTrue(html().contains("three steps"))
        }
    }

    @Test fun twoPanelsWithTheSameNameInEitherOrder() {
        for (reverse in listOf(false, true)) Home().apply {
            discoveries += "another" to other
            if (reverse) discoveries = discoveries.reversed()
            existing = other
            offer()
            add()
            assertEquals(2, reads.count { it == "/found" })
            assertEquals(listOf("POST", "POST/mine"), writes)
            assertTrue(html().contains("Panel added"))
        }
    }

    @Test fun changesBeforeTheTapCancelTheInvitation() {
        for (change in listOf<Home.() -> Unit>({ epoch++ }, { now += 180_000 }, { site = site.copy(network = 2) },
            { site = site.copy(base = "http://192.0.2.50") }, { site = site.copy(panel = panel.copy(address = "192.0.2.80")) },
            { screen = null }, { waiting = false }, { server.stop() })) Home().apply {
            offer()
            change()
            assertEquals(403, tap())
            assertTrue(queue.isEmpty() && writes.isEmpty())
        }
    }

    @Test fun theBrowserKeepsItsProofThroughALastSecondAdd() = with(Home()) {
        val proof = callback(begin()).headers.getValue("Set-Cookie")
        assertTrue(proof.substringAfter("Max-Age=").substringBefore(';').toLong() >= 180 + 240)
    }

    @Test fun theOfferClosesAfterThreeMinutesEvenIfRefreshed() = with(Home()) {
        offer()
        now = 179_999
        assertTrue(html().contains("Add this panel?"))
        now++
        assertEquals(403, tap())
        assertTrue(queue.isEmpty() && writes.isEmpty())
    }

    @Test fun aLastSecondTapCanFinishAndItsResultExpiresFromTheTap() = with(Home()) {
        offer()
        now = 179_000
        var repeatStatus = 0
        afterAccept = { now += 159_000; repeatStatus = tap() }
        add()
        assertEquals(303, repeatStatus)
        assertTrue(queue.isEmpty())
        assertEquals(listOf("POST", "POST/mine"), writes)
        assertTrue(html().contains("Panel added"))
        now = 179_000 + 239_999
        assertEquals(303, tap())
        assertTrue(html().contains("Panel added"))
        now++
        assertEquals(403, tap())
        assertEquals(403, request().status)
        assertTrue(queue.isEmpty())
    }

    @Test fun aDifferentDeviceAfterTheOfferClosesStillNamesTheEntryOnBothScreens() = with(Home()) {
        identity = other
        offer()
        now = 179_000
        afterAccept = { now += 2_000 }
        add()
        assertTrue(html().contains("Garden &lt;light&gt;"))
        assertEquals("Garden <light>", (screen!!.notice as PanelApproval.Notice.Different).entry)
        assertEquals(listOf("POST", "POST/mine"), writes)
    }

    @Test fun ourUnfinishedFlowIsDeletedEvenAfterTheOfferCloses() = with(Home()) {
        first = "authenticate"
        offer()
        now = 179_000
        afterStart = { now += 2_000 }
        add()
        assertEquals(listOf("POST", "DELETE/mine"), writes)
        assertTrue(html().contains("three steps"))
    }

    @Test fun aNullUniqueIdUsesTheDeviceRegistry() = with(Home()) {
        nullUniqueId = true
        offer()
        add()
        assertTrue("config/device_registry/list" in reads)
        assertTrue(html().contains("Panel added"))
    }

    @Test fun onlyOurUnfinishedFlowIsDeleted() {
        for (step in listOf("encryption_key", "authenticate", "name_conflict", "abort", "user")) Home().apply {
            offer()
            answer = step
            add()
            assertEquals(listOf("POST", "POST/mine", "DELETE/mine"), writes)
            assertTrue(html().contains("three steps"))
        }
        Home().apply {
            offer()
            first = "authenticate"
            add()
            assertEquals(listOf("POST", "DELETE/mine"), writes)
        }
    }

    @Test fun lossOfTheAnswerDoesNotReplayTheWriteOrRemoveTheEntry() = with(Home()) {
        offer()
        afterAccept = { throw java.io.IOException() }
        add()
        assertEquals(ours, accepted)
        assertTrue(html().contains("Couldn’t confirm the panel"))
        assertTrue(html().contains("three steps"))
        assertEquals(listOf("POST", "POST/mine", "DELETE/mine"), writes)
    }

    @Test fun withoutAnIdThereIsNoFlowWeCanSafelyCancel() = with(Home()) {
        offer()
        afterStart = { throw java.io.IOException() }
        add()
        assertTrue(html().contains("three steps"))
        assertEquals(listOf("POST"), writes)
    }

    @Test fun aReassignedAddressIsNeverSubmitted() = with(Home()) {
        offer()
        afterStart = { site = site.copy(panel = panel.copy(address = "192.0.2.80")) }
        add(repeatStatus = 403)
        assertEquals(listOf("POST"), writes)
    }

    @Test fun leavingBeforeSubmissionCancelsAndLeavingAfterAcceptanceDoesNotTouchTheNewScreen() {
        Home().apply {
            offer()
            afterStart = { screen = null }
            add()
            assertEquals(listOf("POST", "DELETE/mine"), writes)
            assertEquals(2, changes)
        }
        Home().apply {
            offer()
            val first = requireNotNull(screen)
            afterAccept = { screen = PanelApproval.Window { error("the new screen heard the previous add") } }
            add()
            assertEquals(2, changes)
            assertEquals(null, first.notice)
            assertEquals(null, screen!!.notice)
        }
    }

    @Test fun aDifferentDeviceReportedAfterBackReachesTheWindowThatAcceptedTheAdd() = with(Home()) {
        identity = other
        offer()
        val first = requireNotNull(screen)
        afterAccept = { screen = null }
        add()
        assertEquals("Garden <light>", (first.notice as PanelApproval.Notice.Different).entry)
        assertTrue(html().contains("Garden &lt;light&gt;"))
        assertEquals(null, gate.begin("again", host, site.base))
        assertEquals(listOf("POST", "POST/mine"), writes)
    }

    @Test fun aSubscriptionDoesNotPreventReadingBackTheNewEntry() = with(Home()) {
        offer()
        registryDelay = 1
        afterAccept = { waiting = false }
        add()
        assertEquals(2, reads.count { it == "config/device_registry/list" })
        assertTrue(html().contains("Panel added"))
        assertEquals(listOf("POST", "POST/mine"), writes)
    }

    @Test fun aDifferentIdentityNamesTheEntryOnBothScreensWithoutDeletingIt() = with(Home()) {
        identity = other
        name = "<b>House</b>"
        offer()
        assertTrue(html().contains("&lt;b&gt;House&lt;/b&gt;"))
        add()
        assertTrue(html().contains("Garden &lt;light&gt;"))
        assertEquals("Garden <light>", (screen!!.notice as PanelApproval.Notice.Different).entry)
        assertEquals(listOf("POST", "POST/mine"), writes)
    }
}
