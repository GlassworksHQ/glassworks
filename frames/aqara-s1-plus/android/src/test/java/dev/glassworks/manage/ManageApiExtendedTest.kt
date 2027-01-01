/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * End-to-end and edge-case tests for the extended local Manage API (#4812):
 * discovery, capability inspection, per-client scoped enrollment/approval/revocation, preview & apply,
 * expired approvals, idempotent retries across reconnects & restarts, HA outages, older-panel compatibility,
 * and read-only redacted diagnostics explaining a SIP intercom call with audio and no video.
 */
class ManageApiExtendedTest {
    private var idle = 120
    private var hide = true
    private var radioOn = true
    private var role = "zigbee"
    private var cameraSet = true
    private var haUrl = "http://homeassistant.local:8123/lovelace/0"
    private var relayOn = false
    private val haAdminToken = "ha-admin-token-0123456789abcdef"
    private val f = ManageFixture()

    init {
        val screen = SettingsSection("screen", "Screen", listOf(
            SettingsItem.Switch("Full screen", "Hide Home Assistant's header and sidebar", { hide }, restartsApp = true) { v, d -> hide = v; d(null) },
            SettingsItem.Duration("Turn off when idle", { idle }, listOf(30, 60, 120, 0), { "After $it s" }) { v, d -> idle = v; d(null) },
            SettingsItem.Action("Reboot now", { "" }, "Reboot", needsCode = true) { d -> d(null) },
        ))
        val radio = SettingsSection(
            "radio", "Radio",
            listOf(
                SettingsItem.Choice(
                    "Role", { role }, { listOf("zigbee" to "Zigbee coordinator", "thread" to "Thread border router") },
                    confirm = { if (it == role) null else SettingsItem.Confirm("Change the radio's role?", "Zigbee devices stop.", "Change") },
                ) { v, d -> role = v; d(null) },
            ),
            master = SettingsItem.Switch(
                "Zigbee / Thread radio", "", { radioOn },
                confirm = { on -> if (on) null else SettingsItem.Confirm("Turn the radio off?", "Zigbee devices stop.", "Turn off") },
            ) { v, d -> radioOn = v; d(null) },
        )
        val camera = SettingsSection("camera", "Camera", listOf(
            SettingsItem.SignIn("Stream sign-in", { cameraSet }, { "door-admin" }) { _, d -> d(null) },
        ))
        val dashboard = SettingsSection("dashboard", "Home Assistant & dashboard", listOf(
            SettingsItem.Text("Home Assistant", "Found automatically", SettingsItem.TextKind.ADDRESS, { haUrl }, perPanel = true) { v, d -> haUrl = v; d(null) },
        ))
        val relays = SettingsSection("relay", "Relays", listOf(
            LocalRelay(1, { relayOn }, { relayOn = it }).setting("Front door lock", ""),
        ))
        f.statusFn = { f.status.copy(sections = listOf(screen, radio, camera, dashboard, relays)) }
    }

    private fun client(token: String? = null, server: ManageServer = f.server) = object {
        private fun hdr(extra: Map<String, String>) =
            mapOf("host" to "192.0.2.40:8099", "origin" to "http://192.0.2.77:8099") +
                (token?.let { mapOf("authorization" to "Bearer $it") } ?: emptyMap()) + extra

        fun get(target: String, extra: Map<String, String> = emptyMap()): HttpResponse {
            val path = target.substringBefore('?')
            val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
            return server.handle(HttpRequest("GET", path, query, hdr(extra), ByteArray(0), "192.0.2.77"))
        }

        fun postJson(target: String, body: JSONObject, extra: Map<String, String> = emptyMap()): HttpResponse {
            val path = target.substringBefore('?')
            val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
            val h = hdr(mapOf("content-type" to "application/json") + extra)
            return server.handle(HttpRequest("POST", path, query, h, body.toString().toByteArray(Charsets.UTF_8), "192.0.2.77"))
        }

        fun delete(target: String, extra: Map<String, String> = emptyMap()): HttpResponse {
            val path = target.substringBefore('?')
            val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
            return server.handle(HttpRequest("DELETE", path, query, hdr(extra), ByteArray(0), "192.0.2.77"))
        }
    }

    private fun json(r: HttpResponse) = JSONObject(r.text())

    private fun enrollDirect(name: String, vararg scopes: String, ttlSeconds: Long? = null): Pair<String, String> {
        val body = JSONObject().put("name", name).put("scopes", JSONArray(scopes.toList()))
        if (ttlSeconds != null) body.put("expires_in", ttlSeconds)
        val r = client(haAdminToken).postJson(ManageApi.CLIENTS, body)
        assertEquals(r.text(), 201, r.status)
        val j = json(r)
        return j.getString("token") to j.getJSONObject("client").getString("id")
    }

    @Test fun clientsCanReadPreviewAndApplyEitherWakeSoundKey() {
        var sound = true
        val switch = SettingsItem.Switch("Wake sound", "", { sound }) { on, done -> sound = on; done(null) }.keyed("wake-sound")
        val group = SettingsItem.Group("Sounds", listOf(switch)).keyed("sounds")
        f.statusFn = { f.status.copy(sections = listOf(SettingsSection("assist", "Voice", listOf(group)))) }
        val c = client(enrollDirect("Voice", "diagnostics", "settings").first)
        val stable = "On screen/Wake sound"
        for (key in listOf(stable, "sounds/wake-sound")) {
            val settings = json(c.get("${ManageApi.SETTINGS}?section=assist&key=${dev.glassworks.web.HttpServer.enc(key)}"))
            assertEquals(key, 1, settings.getJSONArray("sections").length())
            val items = settings.getJSONArray("sections").getJSONObject(0).getJSONArray("items")
            assertEquals(1, items.length())
            assertEquals(stable, items.getJSONObject(0).getString("key"))
            assertEquals("Sounds/Wake sound", items.getJSONObject(0).getString("path"))
            val before = sound
            val body = JSONObject().put("section", "assist").put("key", key).put("value", if (before) "off" else "on")
            assertEquals("ready", json(c.postJson(ManageApi.SETTINGS_PREVIEW, body)).getString("status"))
            assertEquals(before, sound)
            assertEquals(200, c.postJson(ManageApi.SETTINGS, body).status)
            assertEquals(!before, sound)
        }
    }

    // ------------------------------------------------------------------ End-to-end client workflow + reconnect across restart

    @Test fun endToEndDiscoverEnrollPreviewApplyRestartAndVerifyWithoutHtmlOrAdb() {
        // 1. Discover & verify panel identity (unauthenticated hello preserves v1 contract).
        val hi = json(client().get(ManageApi.HELLO))
        assertTrue(hi.getBoolean("glassworks"))
        assertEquals("Panel Hub S1 Plus (Glassworks)", hi.getString("model"))

        // 2. Enroll a scoped client using owner's HA admin token.
        val (clientToken, clientId) = enrollDirect("Local CLI", "diagnostics", "settings")
        assertTrue(clientToken.startsWith(ClientStore.TOKEN_PREFIX))
        val c = client(clientToken)

        // 3. Inspect capabilities without parsing HTML or translated strings.
        val caps = json(c.get(ManageApi.CAPABILITIES))
        assertEquals(ManageApi.SCHEMA_VERSION, caps.getInt("schema_version"))
        assertEquals("client", caps.getJSONObject("auth").getString("kind"))
        assertEquals(clientId, caps.getJSONObject("auth").getString("client_id"))
        assertTrue(caps.getJSONObject("features").getBoolean("preview"))
        assertTrue(caps.getJSONObject("features").getBoolean("idempotency"))
        val ops = caps.getJSONArray("operations")
        val byId = (0 until ops.length()).associate { ops.getJSONObject(it).getString("id") to ops.getJSONObject(it) }
        assertTrue(byId.getValue("settings_write").getBoolean("permitted"))
        assertFalse(byId.getValue("screen_capture").getBoolean("permitted"))
        assertTrue(byId.getValue("action_reboot").getBoolean("available_via_api"))
        assertFalse(byId.getValue("action_reboot").getBoolean("permitted"))
        assertFalse(byId.getValue("factory_reset").getBoolean("available_via_api"))
        assertTrue(byId.getValue("factory_reset").getBoolean("panel_step_required"))
        assertEquals("physical_approval_required", byId.getValue("factory_reset").getString("reason_code"))

        // 4. Preview an allowed setting change — does NOT mutate panel state.
        val preview = json(c.postJson(ManageApi.SETTINGS_PREVIEW, JSONObject()
            .put("section", "screen").put("key", "Turn off when idle").put("value", "60")))
        assertEquals("ready", preview.getString("status"))
        assertTrue(preview.getBoolean("valid"))
        assertTrue(preview.getBoolean("allowed"))
        assertTrue(preview.getBoolean("caller_permitted"))
        assertTrue(preview.getBoolean("changed"))
        assertEquals("120", preview.getJSONObject("current").getString("value"))
        assertEquals("60", preview.getJSONObject("proposed").getString("value"))
        assertEquals("preview must not mutate state", 120, idle)
        assertEquals(0, f.onMainCalls)

        // 5. Apply with an Idempotency-Key.
        val applyRes = c.postJson(
            ManageApi.SETTINGS,
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60"),
            extra = mapOf("idempotency-key" to "req-idle-60"),
        )
        assertEquals(200, applyRes.status)
        val applied = json(applyRes)
        assertEquals("applied", applied.getString("status"))
        assertTrue(applied.getBoolean("ok"))
        assertTrue(applied.getBoolean("changed"))
        assertEquals("60", applied.getString("value"))
        assertEquals(60, idle)
        assertEquals(1, f.onMainCalls)

        // 6. Simulate app restart (brand new ManageServer over the same persisted files in f.dir).
        val restarted = ManageServer(
            host = f.host, address = { f.haBase }, setUp = { true },
            sessions = SessionStore(File(f.dir, "sessions.json"), clock = { f.now }),
            code = f.code, signIn = f.signIn, log = f.log,
            qrPaths = emptySet(), qr = { HttpResponse.text(404, "") },
            ownHosts = { setOf("192.0.2.40") },
            monoMs = { f.monoMs }, sweepMs = 0,
            clients = ClientStore(File(f.dir, "clients.json"), clock = { f.now }),
            idempotency = ApiIdempotency(File(f.dir, "api-idempotency.json"), clock = { f.now }),
            wallClock = { f.now },
        )
        val reconnected = client(clientToken, server = restarted)

        // 7. Retrying the same Idempotency-Key after restart replays cleanly without calling apply again.
        val replay = reconnected.postJson(
            ManageApi.SETTINGS,
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60"),
            extra = mapOf("idempotency-key" to "req-idle-60"),
        )
        assertEquals(200, replay.status)
        assertTrue(json(replay).getBoolean("replayed"))
        assertEquals("no duplicate apply on replay", 1, f.onMainCalls)

        // Reusing the same Idempotency-Key with a DIFFERENT value fails with 409 idempotency_conflict.
        val conflict = reconnected.postJson(
            ManageApi.SETTINGS,
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "30"),
            extra = mapOf("idempotency-key" to "req-idle-60"),
        )
        assertEquals(409, conflict.status)
        assertEquals("idempotency_conflict", json(conflict).getString("code"))
        assertEquals(60, idle)

        // 8. Verify persisted setting via filtered read-back.
        val readBack = json(reconnected.get("${ManageApi.SETTINGS}?section=screen&key=Turn+off+when+idle"))
        assertEquals(1, readBack.getJSONArray("sections").length())
        val item = readBack.getJSONArray("sections").getJSONObject(0).getJSONArray("items").getJSONObject(0)
        assertEquals("60", item.getString("value"))
        assertTrue(item.getBoolean("writable"))
    }

    // ------------------------------------------------------------------ Scope enforcement, escalation prevention, revocation & expiry

    @Test fun scopeSeparationPreventsPrivilegeEscalationAndProtectsSensitiveOperations() {
        val (diagToken, _) = enrollDirect("ReadOnly", "diagnostics")
        val ro = client(diagToken)

        // Allowed read-only operations.
        assertEquals(200, ro.get(ManageApi.CAPABILITIES).status)
        assertEquals(200, ro.get(ManageFleet.HEALTH).status)
        assertEquals(200, ro.get(ManageApi.SETTINGS).status)
        assertEquals(200, ro.get(ManageApi.DIAGNOSTICS).status)
        assertEquals(200, ro.get(ManageApi.LOGS).status)
        assertEquals(200, ro.get(ManageFleet.BACKUP).status)

        // Preview is allowed for read-only callers but flags insufficient_scope and does not issue a confirmation token.
        val pv = json(ro.postJson(ManageApi.SETTINGS_PREVIEW, JSONObject()
            .put("section", "radio").put("key", "on").put("value", "off")))
        assertEquals("insufficient_scope", pv.getString("status"))
        assertFalse(pv.getBoolean("caller_permitted"))
        assertFalse(pv.getJSONObject("confirmation").has("id"))
        assertTrue(radioOn)

        // Mutations and sensitive operations are denied with machine-readable insufficient_scope.
        fun assertDeniedScope(res: HttpResponse, expectedScope: String) {
            assertEquals(403, res.status)
            val j = json(res)
            assertEquals("insufficient_scope", j.getString("code"))
            assertEquals(expectedScope, j.getString("required_scope"))
        }
        assertDeniedScope(ro.postJson(ManageApi.SETTINGS, JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60")), "settings")
        assertDeniedScope(ro.postJson(ManageFleet.ACTION, JSONObject().put("action", "restart")), "actions")
        assertDeniedScope(ro.postJson(ManageFleet.ACTION, JSONObject().put("action", "update")), "software")
        assertDeniedScope(ro.postJson(ManageFleet.IDENTIFY, JSONObject().put("name", "Hall")), "actions")
        assertDeniedScope(ro.postJson(ManageFleet.SCREEN, JSONObject().put("size", "small")), "screen")
        assertDeniedScope(ro.postJson(ManageFleet.SHARDS, JSONObject().put("id", "intercom")), "software")
        assertEquals("no configuration changed", 120, idle)
        assertEquals(emptyList<String>(), f.ran)
        assertEquals(emptyList<Int>(), f.asked)

        // An enrolled client cannot enroll new clients, list other clients, or revoke another client.
        val (settingsToken, settingsId) = enrollDirect("Writer", "diagnostics", "settings")
        val wr = client(settingsToken)
        assertEquals("ha_admin_required", json(wr.postJson(ManageApi.CLIENTS, JSONObject().put("name", "Sneaky").put("scopes", JSONArray(listOf("screen"))))).getString("code"))
        assertEquals(403, wr.get(ManageApi.CLIENTS).status)
        assertEquals(403, wr.delete("${ManageApi.CLIENTS}/$settingsId-other").status)
        assertEquals("self inspection works", 200, wr.get(ManageApi.CLIENTS_SELF).status)
        assertEquals("self revocation works", 200, wr.delete("${ManageApi.CLIENTS}/self").status)
        val afterRevoke = wr.get(ManageApi.CAPABILITIES)
        assertEquals(401, afterRevoke.status)
        assertEquals("token_revoked", json(afterRevoke).getString("code"))
    }

    @Test fun expiryRevocationHaAddressChangeAndFactoryResetStopClientAccessImmediately() {
        val (shortToken, shortId) = enrollDirect("Short", "diagnostics", ttlSeconds = 300)
        assertEquals(200, client(shortToken).get(ManageApi.CAPABILITIES).status)

        // Expiry stops access immediately with token_expired.
        f.now += 300_000L
        val exp = client(shortToken).get(ManageApi.CAPABILITIES)
        assertEquals(401, exp.status)
        assertEquals("token_expired", json(exp).getString("code"))
        assertTrue(f.clients.list(f.haBase).none { it.id == shortId })

        // HA address change invalidates clients enrolled for the old HA instance.
        val (haBoundToken, _) = enrollDirect("Bound", "diagnostics")
        assertEquals(200, client(haBoundToken).get(ManageApi.CAPABILITIES).status)
        f.haBase = "http://192.0.2.99:8123"
        val moved = client(haBoundToken).get(ManageApi.CAPABILITIES)
        assertEquals(401, moved.status)
        assertEquals("ha_address_changed", json(moved).getString("code"))

        // Factory reset revokes all enrolled clients.
        val (resetToken, _) = enrollDirect("Resettable", "diagnostics")
        assertEquals(200, client(resetToken).get(ManageApi.CAPABILITIES).status)
        assertTrue(f.server.signOutAll())
        val afterReset = client(resetToken).get(ManageApi.CAPABILITIES)
        assertEquals(401, afterReset.status)
        assertEquals("token_revoked", json(afterReset).getString("code"))
    }

    // ------------------------------------------------------------------ Owner-approved enrollment via Manage Security UI + HA outage recovery

    @Test fun ownerApprovedEnrollmentEnforcesAdminApprovalAndAllowsCodeRevocationDuringHaOutage() {
        // 1. Client initiates enrollment without an HA token.
        val start = client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject()
            .put("name", "Laptop Diagnostics")
            .put("scopes", JSONArray(listOf("diagnostics", "settings"))))
        assertEquals(202, start.status)
        val req = json(start)
        val reqId = req.getString("request_id")
        val pollToken = req.getString("poll_token")
        val code = req.getString("verification_code")
        assertEquals("pending", req.getString("status"))

        // Polling with wrong poll_token is rejected.
        assertEquals(401, client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", reqId).put("poll_token", "wrong-token")).status)
        // Polling while pending returns 202.
        assertEquals(202, client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", reqId).put("poll_token", pollToken)).status)

        // 2. Code-only browser on Manage -> Security CANNOT approve (admin required).
        val codeBrowser = f.Browser(remote = "192.0.2.78").also { b ->
            b.get("/")
            b.post("/manage/code", mapOf("next" to "/"))
            b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        }
        val codeSecurity = codeBrowser.get("/security").text()
        assertTrue(codeSecurity.contains("Laptop Diagnostics"))
        assertTrue(codeSecurity.contains(code))
        assertEquals(403, codeBrowser.post("/security/clients/approve", mapOf("csrf" to codeBrowser.csrf(), "id" to reqId)).status)

        // 3. Home Assistant administrator approves on Manage -> Security.
        val adminBrowser = f.Browser().also { it.signInWithHa() }
        val approved = adminBrowser.post("/security/clients/approve", mapOf("csrf" to adminBrowser.csrf(), "id" to reqId))
        assertEquals(303, approved.status)

        // 4. Client polls and receives its token ONCE.
        val pickup = client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", reqId).put("poll_token", pollToken))
        assertEquals(200, pickup.status)
        val picked = json(pickup)
        val token = picked.getString("token")
        val clientId = picked.getJSONObject("client").getString("id")
        // Second poll gets 410 enrollment_expired (one-shot delivery).
        assertEquals(410, client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", reqId).put("poll_token", pollToken)).status)

        // 5. Home Assistant goes offline: HA Bearer tokens fail, but enrolled client continues working locally!
        f.user = null
        f.monoMs += 120_000L
        f.userChecks.clear()
        assertEquals(401, client(haAdminToken).get(ManageApi.CAPABILITIES).status)
        assertEquals(200, client(token).get(ManageApi.CAPABILITIES).status)
        assertEquals("enrolled client never queries HA", 1, f.userChecks.size) // only the HA admin attempt above

        // 6. Owner at the panel (code sign-in) CAN inspect and revoke the client during the HA outage!
        assertTrue(codeBrowser.get("/security").text().contains("Laptop Diagnostics"))
        assertEquals(303, codeBrowser.post("/security/clients/revoke", mapOf("csrf" to codeBrowser.csrf(), "id" to clientId)).status)
        assertEquals("token_revoked", json(client(token).get(ManageApi.CAPABILITIES)).getString("code"))
    }

    /** #5456: an agent with only the panel's address gets in by what the refusal says, and only once the owner agrees. */
    @Test fun aRequestWithoutATokenSaysHowToAskTheOwnerForOne() {
        val refused = client().get(ManageFleet.HEALTH)
        assertEquals(401, refused.status)
        assertEquals("Bearer", refused.headers["WWW-Authenticate"])
        assertEquals("unauthorized", json(refused).getString("code"))
        assertEquals(ManageApi.UNAUTHORIZED, json(refused).getString("problem"))
        assertTrue("Home Assistant isn't asked about nothing", f.userChecks.isEmpty())
        val guide = json(refused).getJSONObject("enroll")
        assertEquals("hello says the same", guide.toString(), json(client().get(ManageApi.HELLO)).getJSONObject("enroll").toString())
        assertEquals("https://www.glassworks.dev/agents/panel.md", guide.getString("docs"))
        assertEquals("every scope is explained", ManageScope.ALL.map { it.wire }.toSet(), guide.getJSONObject("scopes").keys().asSequence().toSet())
        assertEquals("the example asks for reading only", "[\"diagnostics\"]", guide.getJSONObject("body").getJSONArray("scopes").toString())

        // Follow it word for word.
        assertEquals("POST", guide.getString("method"))
        val start = client().postJson(guide.getString("path"), guide.getJSONObject("body"))
        assertEquals(202, start.status)
        val asked = json(start)
        assertEquals(asked.getString("approval_url"), guide.getJSONObject("approve").getString("path"))
        val poll = guide.getJSONObject("poll")
        val body = JSONObject().also { b -> poll.getJSONObject("body").keys().forEach { b.put(it, asked.getString(it)) } }
        val statuses = poll.getJSONObject("statuses")
        fun ask(b: JSONObject = body) = client().postJson(poll.getString("path"), b).also { assertTrue("${it.status}", statuses.has("${it.status}")) }
        assertEquals("the owner hasn't answered", 202, ask().status)
        val wrong = ask(JSONObject(body.toString()).put("poll_token", "wrong"))
        assertEquals(401, wrong.status)
        assertFalse(json(wrong).getString("problem").contains("Home Assistant"))

        val admin = f.Browser().also { it.signInWithHa() }
        assertEquals(303, admin.post("${guide.getJSONObject("approve").getString("path")}/clients/approve",
            mapOf("csrf" to admin.csrf(), "id" to asked.getString("request_id"))).status)
        val token = json(ask()).getString("token")
        assertEquals(410, ask().status)
        assertEquals(200, client(token).get(ManageFleet.HEALTH).status)
        assertEquals("only what was asked for", 403, client(token).postJson(ManageApi.SETTINGS, JSONObject()).status)
    }

    @Test fun aClientTokenThatEndedSaysHowToAskAgain() {
        fun refusal(token: String, code: String) {
            val r = client(token).get(ManageApi.CAPABILITIES)
            assertEquals(401, r.status)
            assertEquals("Bearer", r.headers["WWW-Authenticate"])
            assertEquals(code, json(r).getString("code"))
            assertEquals(ManageApi.CLIENTS_ENROLL, json(r).getJSONObject("enroll").getString("path"))
        }
        refusal(ClientStore.TOKEN_PREFIX + "made-up", "token_refused")
        val (old, _) = enrollDirect("Short", "diagnostics", ttlSeconds = 300)
        f.now += 300_000L
        refusal(old, "token_expired")
        val (gone, id) = enrollDirect("Gone", "diagnostics")
        assertEquals(200, client(haAdminToken).delete("${ManageApi.CLIENTS}/$id").status)
        refusal(gone, "token_revoked")
        val (bound, _) = enrollDirect("Bound", "diagnostics")
        f.haBase = "http://192.0.2.99:8123"
        refusal(bound, "ha_address_changed")
    }

    @Test fun deniedAndExpiredEnrollmentsReportMachineReadableReasons() {
        val r1 = json(client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject()
            .put("name", "Denied Tool").put("scopes", JSONArray(listOf("diagnostics")))))
        val admin = f.Browser().also { it.signInWithHa() }
        assertEquals(303, admin.post("/security/clients/deny", mapOf("csrf" to admin.csrf(), "id" to r1.getString("request_id"))).status)
        val deniedPoll = client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", r1.getString("request_id")).put("poll_token", r1.getString("poll_token")))
        assertEquals(403, deniedPoll.status)
        assertEquals("enrollment_denied", json(deniedPoll).getString("code"))

        val r2 = json(client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject()
            .put("name", "Expired Tool").put("scopes", JSONArray(listOf("diagnostics")))))
        f.now += PendingEnrollments.ENROLL_TTL_MS + 1_000L
        val expPoll = client().postJson(ManageApi.CLIENTS_ENROLL_POLL, JSONObject()
            .put("request_id", r2.getString("request_id")).put("poll_token", r2.getString("poll_token")))
        assertEquals(410, expPoll.status)
        assertEquals("enrollment_expired", json(expPoll).getString("code"))
    }

    // ------------------------------------------------------------------ Expired confirmation, invalid input, protected settings

    @Test fun expiredApprovalAndInvalidOrProtectedChangesLeaveConfigurationIntact() {
        val (tok, _) = enrollDirect("ConfigTool", "diagnostics", "settings")
        val c = client(tok)

        // Confirmation required via preview issues a confirmation id.
        val pv = json(c.postJson(ManageApi.SETTINGS_PREVIEW, JSONObject()
            .put("section", "radio").put("key", "on").put("value", "off")))
        assertEquals("approval_required", pv.getString("status"))
        val confirmId = pv.getJSONObject("confirmation").getString("id")

        // Advance monotonic clock past 5-minute confirmation expiry -> explicit approval_expired.
        f.monoMs += 5 * 60_000L + 1_000L
        val expired = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "radio").put("key", "on").put("value", "off").put("answer", confirmId))
        assertEquals(409, expired.status)
        assertEquals("approval_expired", json(expired).getString("code"))
        assertTrue("radio stays on after expired approval", radioOn)

        // Wrong answer -> approval_mismatch, radio stays on.
        val wrong = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "radio").put("key", "on").put("value", "off").put("answer", "bogus-id"))
        assertEquals(409, wrong.status)
        assertEquals("approval_mismatch", json(wrong).getString("code"))
        assertTrue(radioOn)

        // Fresh answer from the 409 response succeeds.
        val freshId = json(wrong).getJSONObject("ask").getString("id")
        val ok = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "radio").put("key", "on").put("value", "off").put("answer", freshId))
        assertEquals(200, ok.status)
        assertFalse(radioOn)

        // Invalid input returns 422 with machine-readable code and leaves idle untouched.
        val badVal = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "screen").put("key", "Turn off when idle").put("value", "45"))
        assertEquals(422, badVal.status)
        assertEquals("invalid_option", json(badVal).getString("code"))
        assertEquals(120, idle)

        // Malformed JSON returns 400 invalid_json.
        val badJson = f.Browser().postJson(ManageApi.SETTINGS, "{not json", mapOf("authorization" to "Bearer $tok"))
        assertEquals(400, badJson.status)
        assertEquals("invalid_json", json(badJson).getString("code"))

        // Local-only / per-panel / write-only / physical-approval settings remain protected.
        val haBlocked = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "dashboard").put("key", "Home Assistant").put("value", "http://192.0.2.99:8123"))
        assertEquals(422, haBlocked.status)
        assertEquals("per_panel_protected", json(haBlocked).getString("code"))
        assertTrue(json(haBlocked).getBoolean("panel_step_required"))
        assertEquals("http://homeassistant.local:8123/lovelace/0", haUrl)

        val relayBlocked = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "relay").put("key", "Front door lock").put("value", "on"))
        assertEquals(422, relayBlocked.status)
        assertEquals("per_panel_protected", json(relayBlocked).getString("code"))
        assertFalse("door relay stays untouched", relayOn)

        val signInBlocked = c.postJson(ManageApi.SETTINGS, JSONObject()
            .put("section", "camera").put("key", "Stream sign-in").put("value", "secret"))
        assertEquals(422, signInBlocked.status)
        assertEquals("write_only_credential", json(signInBlocked).getString("code"))
        assertTrue(json(signInBlocked).getBoolean("panel_step_required"))
    }

    // ------------------------------------------------------------------ Older-panel compatibility fallback

    @Test fun olderPanelWithoutExtendedEndpointsFailsSafelyOnPreviewAndCapabilitiesAndStillServesV1() {
        // Simulate an older v1 panel that only handles /manage/api/hello, /manage/api/settings, /manage/api/health.
        val v1Only: (HttpRequest) -> HttpResponse = { req ->
            when (req.path) {
                ManageApi.HELLO, ManageApi.SETTINGS, ManageFleet.HEALTH -> f.server.handle(req)
                else -> HttpResponse(404, mapOf("Content-Type" to "application/json"), """{"problem":"Not found."}""".toByteArray())
            }
        }
        fun req(method: String, path: String, body: ByteArray = ByteArray(0)) =
            v1Only(HttpRequest(method, path, emptyMap(), mapOf("host" to "192.0.2.40:8099", "authorization" to "Bearer $haAdminToken"), body, "192.0.2.77"))

        assertEquals(200, req("GET", ManageApi.HELLO).status)
        assertEquals("older panel returns 404 for capabilities", 404, req("GET", ManageApi.CAPABILITIES).status)
        assertEquals("preview path fails safely with 404 instead of mutating", 404, req("POST", ManageApi.SETTINGS_PREVIEW).status)
        assertEquals("no mutation on older panel", 120, idle)
        assertEquals("v1 settings still readable", 200, req("GET", ManageApi.SETTINGS).status)
        assertEquals("v1 health still readable", 200, req("GET", ManageFleet.HEALTH).status)
    }

    // ------------------------------------------------------------------ Read-only SIP Intercom video diagnostics (no secrets/media/controls)

    @Test fun readOnlyClientExplainsSipAudioWithoutVideoAcrossFailureModesWithoutSecretsOrControls() {
        val (roToken, _) = enrollDirect("Troubleshooter", "diagnostics")
        val ro = client(roToken)

        // Seed sensitive log lines to verify diagnostics & logs scrub everything (tokens, passwords, ADB keys, Wi-Fi SSID).
        f.log.append(LogEntry(f.now - 1000, LogEntry.Level.WARNING, "Manage", "adb key AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"))
        f.log.append(LogEntry(f.now - 500, LogEntry.Level.INFO, "App", "client token $roToken and password=my-sip-pass"))
        f.status = f.status.copy(tiles = listOf(
            Tile("Home Assistant", "Connected", "homeassistant.local", Tile.Tone.OK),
            Tile("Wi-Fi", "MySecretHomeWifi", "−52 dBm · 192.0.2.40", Tile.Tone.OK, inFile = "Connected"),
        ))

        fun publishIntercom(
            diagnosis: String, videoOffered: Boolean, packetsRx: Long, packetsDropped: Long,
            surfaceAttached: Boolean, firstFrame: Boolean,
        ) {
            f.shardDiagnosticsList = listOf(
                ShardDiagnostic(
                    id = "intercom",
                    name = "Intercom",
                    version = "1.1.0",
                    enabled = true,
                    running = true,
                    uses = listOf("network", "microphone", "speaker", "camera"),
                    statusState = if (diagnosis == "displayed") "ok" else "problem",
                    statusText = "Registered",
                    snapshot = ShardDiagnostic.Snapshot(
                        schemaVersion = 1,
                        state = if (diagnosis == "displayed") "ok" else "problem",
                        summary = "video_$diagnosis",
                        fields = linkedMapOf(
                            "sip_registration" to "registered",
                            "call_state" to "idle",
                            "call_scope" to "last",
                            "audio_established" to "true",
                            "video_offered" to videoOffered.toString(),
                            "video_packets_received" to packetsRx.toString(),
                            "video_packets_dropped" to packetsDropped.toString(),
                            "video_surface_attached" to surfaceAttached.toString(),
                            "video_first_frame_displayed" to firstFrame.toString(),
                            "video_diagnosis" to diagnosis,
                        ),
                        updatedAtMs = f.now,
                    ),
                ),
            )
        }

        // Case 1: Missing video offer.
        publishIntercom("no_video_offer", videoOffered = false, packetsRx = 0, packetsDropped = 0, surfaceAttached = false, firstFrame = false)
        val case1 = json(ro.get("${ManageApi.DIAGNOSTICS}?shard=intercom&include_report=1"))
        val d1 = case1.getJSONArray("shards").getJSONObject(0).getJSONObject("diagnostics").getJSONObject("fields")
        assertEquals("registered", d1.getString("sip_registration"))
        assertEquals("false", d1.getString("video_offered"))
        assertEquals("no_video_offer", d1.getString("video_diagnosis"))

        // Verify redaction across entire diagnostics payload (tiles, logs, report).
        val fullText = case1.toString()
        assertFalse("Wi-Fi SSID never exposed", fullText.contains("MySecretHomeWifi"))
        assertFalse("client token never exposed", fullText.contains(roToken))
        assertFalse("password never exposed", fullText.contains("my-sip-pass"))
        assertFalse("ADB fingerprint never exposed", fullText.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse("JWT from diagnostics report scrubbed", fullText.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse("ESPHome noise key scrubbed", fullText.contains("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="))

        // Case 2: Video offered, but zero packets received.
        publishIntercom("no_packets_received", videoOffered = true, packetsRx = 0, packetsDropped = 0, surfaceAttached = true, firstFrame = false)
        val d2 = json(ro.get("${ManageApi.DIAGNOSTICS}?shard=intercom"))
            .getJSONArray("shards").getJSONObject(0).getJSONObject("diagnostics").getJSONObject("fields")
        assertEquals("true", d2.getString("video_offered"))
        assertEquals("0", d2.getString("video_packets_received"))
        assertEquals("no_packets_received", d2.getString("video_diagnosis"))

        // Case 3: Video offered + packets received, but packets dropped / no frame displayed (e.g., Dahua FU-A bug).
        publishIntercom("packets_dropped", videoOffered = true, packetsRx = 42, packetsDropped = 42, surfaceAttached = true, firstFrame = false)
        val d3 = json(ro.get("${ManageApi.DIAGNOSTICS}?shard=intercom"))
            .getJSONArray("shards").getJSONObject(0).getJSONObject("diagnostics").getJSONObject("fields")
        assertEquals("42", d3.getString("video_packets_received"))
        assertEquals("42", d3.getString("video_packets_dropped"))
        assertEquals("false", d3.getString("video_first_frame_displayed"))
        assertEquals("packets_dropped", d3.getString("video_diagnosis"))

        // Case 4: Video displayed cleanly.
        publishIntercom("displayed", videoOffered = true, packetsRx = 120, packetsDropped = 0, surfaceAttached = true, firstFrame = true)
        val d4 = json(ro.get("${ManageApi.DIAGNOSTICS}?shard=intercom"))
            .getJSONArray("shards").getJSONObject(0).getJSONObject("diagnostics").getJSONObject("fields")
        assertEquals("true", d4.getString("video_first_frame_displayed"))
        assertEquals("displayed", d4.getString("video_diagnosis"))

        // Read-only client still has zero access to images, credentials, or door relay controls.
        assertEquals(403, ro.postJson(ManageFleet.SCREEN, JSONObject().put("size", "small")).status)
        assertEquals(403, ro.postJson(ManageApi.SETTINGS, JSONObject().put("section", "relay").put("key", "Front door lock").put("value", "on")).status)
        assertFalse(relayOn)
        val settings = ro.get(ManageApi.SETTINGS).text()
        assertFalse("Sign-in username never leaked", settings.contains("door-admin"))

        // Legacy /health also redacts Wi-Fi SSID for diagnostics-scoped clients.
        val healthText = ro.get(ManageFleet.HEALTH).text()
        assertFalse("Wi-Fi SSID never exposed on /health to scoped client", healthText.contains("MySecretHomeWifi"))

        // Log search oracle regression: searching by ADB fingerprint prefix must return 0 matches.
        val oracle = json(ro.get("${ManageApi.LOGS}?q=AA:BB"))
        assertEquals(0, oracle.getJSONArray("entries").length())
    }

    @Test fun previewNeverLeaksPinStateAndSettingsRedactUrlSecretsAndNoOpSkipsConfirmation() {
        var pinSet = true
        var radioMode = "off"
        var extraHosts = ""
        val security = SettingsSection(
            "security", "Security",
            listOf(
                SettingsItem.SignIn("PIN", { pinSet }, { "" }, digits = 4..8) { _, d -> d(null) },
            ),
        )
        val dashboard = SettingsSection(
            "dashboard", "Dashboard",
            listOf(
                SettingsItem.Text(
                    "Dashboard address", "", SettingsItem.TextKind.ADDRESS,
                    value = { "http://192.0.2.10:8123/lovelace?auth=super-secret-query" },
                    perPanel = true,
                ) { _, d -> d(null) },
                SettingsItem.Text(
                    "Trusted HTTP addresses", "", SettingsItem.TextKind.ADDRESS,
                    value = { extraHosts },
                    restartsApp = true,
                ) { v, d -> extraHosts = v; d(null) },
            ),
        )
        val radio = SettingsSection(
            "radio", "Radio",
            listOf(
                SettingsItem.Choice(
                    "Radio mode",
                    { radioMode },
                    { listOf("off" to "Off", "zigbee" to "Zigbee") },
                    confirm = { SettingsItem.Confirm("Change radio", "Are you sure?", "Apply") },
                ) { v, d -> radioMode = v; d(null) },
            ),
        )
        f.statusFn = { f.status.copy(sections = listOf(security, dashboard, radio)) }
        val (tok, _) = enrollDirect("Diag+Settings", "diagnostics", "settings")
        val c = client(tok)

        // PIN preview must never leak current.set.
        val pinPreview = json(c.postJson(ManageApi.SETTINGS_PREVIEW, JSONObject().put("section", "security").put("key", "PIN").put("value", "1234")))
        assertEquals("blocked", pinPreview.getString("status"))
        assertFalse("PIN configured state must not leak", pinPreview.getJSONObject("current").has("set"))

        // URL query secrets in Text settings are redacted for scoped clients, and Trusted HTTP addresses is HA-admin-only.
        val dashboardSettings = json(c.get("${ManageApi.SETTINGS}?section=dashboard"))
        assertFalse("URL query secret scrubbed", dashboardSettings.toString().contains("super-secret-query"))
        val dashItems = dashboardSettings.getJSONArray("sections").getJSONObject(0).getJSONArray("items")
        val hostsMeta = (0 until dashItems.length()).map { dashItems.getJSONObject(it) }
            .first { it.getString("title") == "Trusted HTTP addresses" }
        assertFalse("Trusted HTTP addresses not writable by scoped client", hostsMeta.getBoolean("writable"))
        assertEquals("ha_admin_required", hostsMeta.getString("reason_code"))

        val hostsPreview = json(c.postJson(ManageApi.SETTINGS_PREVIEW, JSONObject().put("section", "dashboard").put("key", hostsMeta.getString("key")).put("value", "192.0.2.55")))
        assertEquals("blocked", hostsPreview.getString("status"))
        assertEquals("ha_admin_required", hostsPreview.getString("reason_code"))

        val hostsWriteDenied = c.postJson(ManageApi.SETTINGS, JSONObject().put("section", "dashboard").put("key", hostsMeta.getString("key")).put("value", "192.0.2.55"))
        assertEquals(403, hostsWriteDenied.status)
        assertEquals("ha_admin_required", json(hostsWriteDenied).getString("code"))
        assertEquals("", extraHosts)

        // HA admin token can still update Trusted HTTP addresses (v1 compatibility).
        val hostsWriteAdmin = client(haAdminToken).postJson(ManageApi.SETTINGS, JSONObject().put("section", "dashboard").put("key", hostsMeta.getString("key")).put("value", "192.0.2.55"))
        assertEquals(200, hostsWriteAdmin.status)
        assertEquals("192.0.2.55", extraHosts)

        // No-op change on a confirmation-bearing setting returns 200 unchanged without demanding confirmation.
        val noop = c.postJson(ManageApi.SETTINGS, JSONObject().put("section", "radio").put("key", "Radio mode").put("value", "off"))
        assertEquals(200, noop.status)
        assertEquals("unchanged", json(noop).getString("status"))

        // Retrying an expired confirmation token keeps returning approval_expired.
        val firstAsk = c.postJson(ManageApi.SETTINGS, JSONObject().put("section", "radio").put("key", "Radio mode").put("value", "zigbee"))
        assertEquals(409, firstAsk.status)
        val ticket = json(firstAsk).getJSONObject("ask").getString("id")
        f.monoMs += 10 * 60_000L
        val retry1 = c.postJson(ManageApi.SETTINGS, JSONObject().put("section", "radio").put("key", "Radio mode").put("value", "zigbee").put("answer", ticket))
        assertEquals(409, retry1.status)
        assertEquals("approval_expired", json(retry1).getString("code"))
        val retry2 = c.postJson(ManageApi.SETTINGS, JSONObject().put("section", "radio").put("key", "Radio mode").put("value", "zigbee").put("answer", ticket))
        assertEquals(409, retry2.status)
        assertEquals("approval_expired", json(retry2).getString("code"))
    }

    @Test fun scopedActionsEnforceFrameAndSetupBoundaries() {
        f.frameUpdate = PanelUpdate("2.1.0", installing = false)
        f.canReboot = true
        f.canControlSetup = true

        val (actionsToken, _) = enrollDirect("Actions Only", "diagnostics", "actions")
        val actionsClient = client(actionsToken)

        // Capabilities mark open-setup/close-setup as HA-admin-only and health hides them from scoped clients.
        val caps = json(actionsClient.get(ManageApi.CAPABILITIES))
        val ops = caps.getJSONArray("operations")
        val byId = (0 until ops.length()).associate { ops.getJSONObject(it).getString("id") to ops.getJSONObject(it) }
        assertTrue(byId.getValue("action_reboot").getBoolean("permitted"))
        assertFalse(byId.getValue("action_install_frame").getBoolean("permitted"))
        assertFalse(byId.getValue("action_open_setup").getBoolean("permitted"))
        assertEquals("ha_admin_required", byId.getValue("action_open_setup").getString("reason_code"))
        assertFalse(byId.getValue("action_close_setup").getBoolean("permitted"))
        assertEquals("ha_admin_required", byId.getValue("action_close_setup").getString("reason_code"))

        val clientHealth = json(actionsClient.get(ManageFleet.HEALTH))
        val clientActions = (0 until clientHealth.getJSONArray("actions").length()).map { clientHealth.getJSONArray("actions").getString(it) }
        assertTrue("reboot" in clientActions)
        assertFalse("open-setup" in clientActions)
        assertFalse("close-setup" in clientActions)

        // Actions scope can reboot, cannot install-frame (software scope), and cannot open/close setup (HA admin only).
        assertEquals(200, actionsClient.postJson(ManageFleet.ACTION, JSONObject().put("action", "reboot")).status)
        assertTrue("reboot" in f.ran)

        val frameDenied = actionsClient.postJson(ManageFleet.ACTION, JSONObject().put("action", "install-frame"))
        assertEquals(403, frameDenied.status)
        assertEquals("insufficient_scope", json(frameDenied).getString("code"))
        assertEquals("software", json(frameDenied).getString("required_scope"))

        val openDenied = actionsClient.postJson(ManageFleet.ACTION, JSONObject().put("action", "open-setup"))
        assertEquals(403, openDenied.status)
        assertEquals("ha_admin_required", json(openDenied).getString("code"))
        assertFalse("open-setup" in f.ran)

        val closeDenied = actionsClient.postJson(ManageFleet.ACTION, JSONObject().put("action", "close-setup"))
        assertEquals(403, closeDenied.status)
        assertEquals("ha_admin_required", json(closeDenied).getString("code"))
        assertFalse("close-setup" in f.ran)

        // Software scope can run install-frame.
        val (softwareToken, _) = enrollDirect("Software Only", "software")
        assertEquals(200, client(softwareToken).postJson(ManageFleet.ACTION, JSONObject().put("action", "install-frame")).status)
        assertTrue("install-frame" in f.ran)

        // Live HA admin can still run open-setup and close-setup.
        assertEquals(200, client(haAdminToken).postJson(ManageFleet.ACTION, JSONObject().put("action", "open-setup")).status)
        assertEquals(200, client(haAdminToken).postJson(ManageFleet.ACTION, JSONObject().put("action", "close-setup")).status)
        assertTrue("open-setup" in f.ran)
        assertTrue("close-setup" in f.ran)
    }

    // ------------------------------------------------------------------ MCP shard loopback service-binding isolation (#4813)

    @Test fun loopbackServiceBindingIsolatesMcpAndManageApiTokensAndBlocksHaAdminPassthrough() {
        fun loopback(token: String?, serviceHeader: String? = ManageApi.MCP_SERVICE) = object {
            private fun hdr(extra: Map<String, String>) =
                mapOf("host" to "127.0.0.1:8099") +
                    (serviceHeader?.let { mapOf(ManageApi.SERVICE_HEADER to it) } ?: emptyMap()) +
                    (token?.let { mapOf("authorization" to "Bearer $it") } ?: emptyMap()) + extra

            fun get(target: String): HttpResponse {
                val path = target.substringBefore('?')
                val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
                return f.server.handle(HttpRequest("GET", path, query, hdr(emptyMap()), ByteArray(0), "127.0.0.1"))
            }

            fun postJson(target: String, body: JSONObject, extra: Map<String, String> = emptyMap()): HttpResponse {
                val path = target.substringBefore('?')
                val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
                return f.server.handle(
                    HttpRequest("POST", path, query, hdr(mapOf("content-type" to "application/json") + extra),
                        body.toString().toByteArray(Charsets.UTF_8), "127.0.0.1"),
                )
            }
        }

        // Direct enrollment with service="mcp" needs no extra on-panel confirmation.
        val enrollMcp = client(haAdminToken).postJson(
            ManageApi.CLIENTS,
            JSONObject()
                .put("name", "Local MCP Agent")
                .put("service", ManageApi.MCP_SERVICE)
                .put("scopes", JSONArray(listOf("diagnostics", "settings"))),
        )
        assertEquals(201, enrollMcp.status)
        val mcpJson = json(enrollMcp)
        val mcpToken = mcpJson.getString("token")
        val mcpClientId = mcpJson.getJSONObject("client").getString("id")
        assertEquals(ManageApi.MCP_SERVICE, mcpJson.getJSONObject("client").getString("service"))
        assertTrue(f.shown.isEmpty())

        val (manageToken, _) = enrollDirect("Direct CLI", "diagnostics", "settings")

        // 1. MCP token works over loopback with X-Glassworks-Service: mcp.
        val mcpCaps = loopback(mcpToken).get(ManageApi.CAPABILITIES)
        assertEquals(200, mcpCaps.status)
        assertEquals(ManageApi.MCP_SERVICE, json(mcpCaps).getJSONObject("auth").getString("service"))

        // 2. MCP token is REJECTED on LAN /manage/api/* even if the LAN caller spoofs X-Glassworks-Service: mcp.
        val lanDirect = client(mcpToken).get(ManageApi.CAPABILITIES)
        assertEquals(403, lanDirect.status)
        assertEquals("service_mismatch", json(lanDirect).getString("code"))
        val lanSpoofed = client(mcpToken).get(ManageApi.CAPABILITIES, extra = mapOf(ManageApi.SERVICE_HEADER to ManageApi.MCP_SERVICE))
        assertEquals(403, lanSpoofed.status)
        assertEquals("service_mismatch", json(lanSpoofed).getString("code"))

        // 3. manage-api token is REJECTED on loopback when X-Glassworks-Service: mcp is set.
        val wrongService = loopback(manageToken).get(ManageApi.CAPABILITIES)
        assertEquals(403, wrongService.status)
        assertEquals("service_mismatch", json(wrongService).getString("code"))

        // 4. HA admin token is NEVER accepted over loopback when X-Glassworks-Service: mcp is set.
        val haViaMcp = loopback(haAdminToken).get(ManageApi.CAPABILITIES)
        assertEquals(401, haViaMcp.status)
        assertEquals("token_refused", json(haViaMcp).getString("code"))

        // MCP clients sign in with OAuth: the shard passes these answers on, so none points them to a manage-api token.
        val noToken = loopback(null).get(ManageApi.CAPABILITIES)
        assertEquals(401, noToken.status)
        assertEquals("unauthorized", json(noToken).getString("code"))
        assertEquals("token_refused", json(loopback(ClientStore.TOKEN_PREFIX + "made-up").get(ManageApi.CAPABILITIES)).getString("code"))
        for (r in listOf(noToken, haViaMcp, loopback(ClientStore.TOKEN_PREFIX + "made-up").get(ManageApi.CAPABILITIES), loopback(null).get(ManageApi.HELLO)))
            assertFalse(r.text(), json(r).has("enroll"))

        // 5. Malformed loopback X-Glassworks-Service is refused.
        val badHeader = loopback(mcpToken, serviceHeader = "../bad").get(ManageApi.CAPABILITIES)
        assertEquals(403, badHeader.status)
        assertEquals("service_mismatch", json(badHeader).getString("code"))

        // 6. Preview -> apply -> read-back works over loopback MCP service, and instant revocation stops it.
        val preview = loopback(mcpToken).postJson(
            ManageApi.SETTINGS_PREVIEW,
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "30"),
        )
        assertEquals(200, preview.status)
        assertEquals("ready", json(preview).getString("status"))
        assertEquals(120, idle)

        val applied = loopback(mcpToken).postJson(
            ManageApi.SETTINGS,
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "30"),
            extra = mapOf("idempotency-key" to "mcp-idle-30"),
        )
        assertEquals(200, applied.status)
        assertEquals("30", json(applied).getString("value"))
        assertEquals(30, idle)

        // Revoking the MCP client in Core immediately cuts off loopback access.
        assertEquals(200, client(haAdminToken).delete("${ManageApi.CLIENTS}/$mcpClientId").status)
        val afterRevoke = loopback(mcpToken).get(ManageApi.CAPABILITIES)
        assertEquals(401, afterRevoke.status)
        assertEquals("token_revoked", json(afterRevoke).getString("code"))
        assertFalse(json(afterRevoke).has("enroll"))

        // 7. A non-diagnostics client still gets Core's accurate operations availability matrix on /clients/self.
        val swEnroll = client(haAdminToken).postJson(
            ManageApi.CLIENTS,
            JSONObject()
                .put("name", "Software Only MCP")
                .put("service", ManageApi.MCP_SERVICE)
                .put("scopes", JSONArray(listOf("software"))),
        )
        assertEquals(201, swEnroll.status)
        val swToken = json(swEnroll).getString("token")
        assertEquals(403, loopback(swToken).get(ManageApi.CAPABILITIES).status)
        val swSelf = loopback(swToken).get(ManageApi.CLIENTS_SELF)
        assertEquals(200, swSelf.status)
        assertEquals("which panel it is, for the MCP server's title", "Panel Hub S1 Plus (Glassworks)", json(swSelf).getString("model"))
        val swOps = json(swSelf).getJSONArray("operations")
        val byId = (0 until swOps.length()).associate {
            val o = swOps.getJSONObject(it)
            o.getString("id") to o
        }
        assertTrue(byId["action_check_updates"]!!.getBoolean("permitted"))
        assertFalse("unavailable update must not be permitted", byId["action_install_update"]!!.getBoolean("permitted"))
        assertFalse("unavailable frame update must not be permitted", byId["action_install_frame"]!!.getBoolean("permitted"))
        assertFalse("ungranted scope must not be permitted", byId["health"]!!.getBoolean("permitted"))
    }

    @Test fun capabilitiesAndDiagnosticsExposeGitCommitAndDisplay() {
        f.status = f.status.copy(
            gitCommit = "abcdef0123456789abcdef0123456789abcdef01",
            display = PanelDisplay(1440, 720, 2.0f, 320),
        )
        val (diagToken, _) = enrollDirect("Dashboard Auditor", "diagnostics")
        val c = client(diagToken)

        val capsPanel = json(c.get(ManageApi.CAPABILITIES)).getJSONObject("panel")
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", capsPanel.getString("git_commit"))
        assertEquals(1440, capsPanel.getJSONObject("display").getInt("width"))
        assertEquals(720, capsPanel.getJSONObject("display").getInt("height"))
        assertEquals(2.0, capsPanel.getJSONObject("display").getDouble("density"), 0.001)
        assertEquals(320, capsPanel.getJSONObject("display").getInt("dpi"))

        val diagPanel = json(c.get(ManageApi.DIAGNOSTICS)).getJSONObject("panel")
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", diagPanel.getString("git_commit"))
        assertEquals(1440, diagPanel.getJSONObject("display").getInt("width"))
        assertEquals(720, diagPanel.getJSONObject("display").getInt("height"))
    }

    @Test fun engineDiagnosticsReportsVitroViewsIslandsFallbacksAndRedacts() {
        val secretJwt = listOf("eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJ2aXRybyJ9", "c2lnbmF0dXJl").joinToString(".")
        val homeView = dev.glassworks.engine.ViewDrawing(
            name = "Home",
            islands = listOf(
                dev.glassworks.engine.CardInBrowser(
                    where = "home › section 1 › card 2 (custom:example-card)",
                    why = "custom card token=$secretJwt",
                ),
            ),
        )
        val mapView = dev.glassworks.engine.ViewDrawing(
            name = "Map",
            frontend = "a `map` card",
        )
        val cleanView = dev.glassworks.engine.ViewDrawing(name = "Lights")
        val crowdedView = dev.glassworks.engine.ViewDrawing(
            name = "Crowded",
            islands = (1..35).map { i -> dev.glassworks.engine.CardInBrowser("card $i", "custom") },
        )
        f.engineDiagnostic = EngineDiagnostic(
            name = "Vitro",
            vitroEnabled = true,
            vitroActive = true,
            sentinelDisabled = false,
            drawing = dev.glassworks.engine.Drawing(
                shown = homeView,
                iconSets = { listOf("phu", "bha") },
                views = { listOf(homeView, mapView, cleanView, crowdedView) },
            ),
        )

        val (diagToken, _) = enrollDirect("Vitro Auditor", "diagnostics")
        val c = client(diagToken)

        val caps = json(c.get(ManageApi.CAPABILITIES))
        assertTrue(caps.getJSONObject("features").getBoolean("engine_diagnostics"))

        val diag = json(c.get("${ManageApi.DIAGNOSTICS}?log_limit=0"))
        assertFalse("JWT secret must be redacted from engine diagnostics", diag.toString().contains(secretJwt))

        val engine = diag.getJSONObject("engine")
        assertEquals("Vitro", engine.getString("name"))
        assertTrue(engine.getBoolean("vitro_enabled"))
        assertTrue(engine.getBoolean("vitro_active"))
        assertFalse(engine.getBoolean("sentinel_disabled"))

        val shown = engine.getJSONObject("shown")
        assertEquals("Home", shown.getString("name"))
        assertEquals("mixed", shown.getString("mode"))
        assertEquals(1, shown.getInt("island_count"))
        assertEquals("home › section 1 › card 2 (custom:example-card)", shown.getJSONArray("islands").getJSONObject(0).getString("where"))
        assertFalse(shown.has("fallback_reason"))

        val views = engine.getJSONArray("views")
        assertEquals(4, views.length())
        assertEquals("frontend", views.getJSONObject(1).getString("mode"))
        assertEquals("a `map` card", views.getJSONObject(1).getString("fallback_reason"))
        assertEquals("native", views.getJSONObject(2).getString("mode"))
        assertEquals(0, views.getJSONObject(2).getInt("island_count"))
        assertEquals(35, views.getJSONObject(3).getInt("island_count"))
        assertEquals(32, views.getJSONObject(3).getJSONArray("islands").length())
        assertTrue(views.getJSONObject(3).getBoolean("islands_truncated"))

        val iconSets = engine.getJSONArray("unread_icon_sets")
        assertEquals(listOf("phu", "bha"), (0 until iconSets.length()).map { iconSets.getString(it) })

        // Sentinel-disabled / inactive Vitro omits `shown` and empties `views`/`unread_icon_sets` even if a stale drawing is passed.
        f.engineDiagnostic = EngineDiagnostic(
            name = "GeckoView 159",
            vitroEnabled = true,
            vitroActive = false,
            sentinelDisabled = true,
            drawing = dev.glassworks.engine.Drawing(
                shown = homeView,
                iconSets = { listOf("phu") },
                views = { listOf(homeView) },
            ),
        )
        val offEngine = json(c.get("${ManageApi.DIAGNOSTICS}?log_limit=0")).getJSONObject("engine")
        assertEquals("GeckoView 159", offEngine.getString("name"))
        assertTrue(offEngine.getBoolean("vitro_enabled"))
        assertFalse(offEngine.getBoolean("vitro_active"))
        assertTrue(offEngine.getBoolean("sentinel_disabled"))
        assertFalse(offEngine.has("shown"))
        assertEquals(0, offEngine.getJSONArray("views").length())
        assertEquals(0, offEngine.getJSONArray("unread_icon_sets").length())

        // Bounds capping on views (>64) and unread_icon_sets (>32).
        f.engineDiagnostic = EngineDiagnostic(
            name = "Vitro",
            vitroEnabled = true,
            vitroActive = true,
            drawing = dev.glassworks.engine.Drawing(
                shown = cleanView,
                iconSets = { (1..35).map { "set$it" } },
                views = { (1..70).map { dev.glassworks.engine.ViewDrawing("View $it") } },
            ),
        )
        val capped = json(c.get("${ManageApi.DIAGNOSTICS}?log_limit=0")).getJSONObject("engine")
        assertEquals(64, capped.getJSONArray("views").length())
        assertTrue(capped.getBoolean("views_truncated"))
        assertEquals(32, capped.getJSONArray("unread_icon_sets").length())
        assertTrue(capped.getBoolean("unread_icon_sets_truncated"))
    }

    // ------------------------------------------------------------------ Manage -> Security pending client approval cards

    @Test fun securityPendingClientCardOrderScopesAndBothSignInKinds() {
        val enroll = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "Claude Code").put("scopes", JSONArray(listOf("screen", "diagnostics", "actions"))),
        ))
        val reqId = enroll.getString("request_id")
        val code = enroll.getString("verification_code")
        f.now += PendingEnrollments.ENROLL_TTL_MS - 4 * 60_000L

        val admin = f.Browser().also { it.signInWithHa() }
        val page = admin.get("/security").text()

        // Pending approval card comes at the top of Security, before Signed-in browsers.
        val askAt = page.indexOf("""<section class="ask"""")
        val browsersAt = page.indexOf("Signed-in browsers")
        assertTrue("pending card must exist", askAt >= 0)
        assertTrue("pending card must appear before Signed-in browsers", askAt < browsersAt)

        val card = page.substring(askAt, page.indexOf("</section>", askAt))
        assertTrue(card.contains("Waiting for you"))
        assertTrue(card.contains("""<bdi class="nm">Claude Code</bdi> wants to manage this panel"""))
        assertTrue(card.contains("Only approve it if you just asked for this and the code is the same there."))
        assertTrue(card.contains("What it may do"))
        assertTrue(card.contains("Access lasts 30 days"))
        assertTrue(card.contains("Code"))
        assertTrue(card.contains("""id="ask-$reqId-val" aria-labelledby="ask-$reqId-code" dir="ltr">$code</code>"""))
        assertTrue(card.contains("Request expires in 4 min"))

        // Only asked-for scopes appear, in fixed ManageScope order, never raw wire names.
        val diagIdx = card.indexOf("See the panel's health, settings and log")
        val actIdx = card.indexOf("Reload, restart or identify the panel")
        val screenIdx = card.indexOf("Take pictures of the screen")
        assertTrue("all asked-for scopes shown in fixed order", diagIdx in 0 until actIdx && actIdx < screenIdx)
        assertFalse("unasked settings scope omitted", card.contains("Change settings"))
        assertFalse("unasked software scope omitted", card.contains("Install updates and official shards"))
        assertFalse("no raw scope name diagnostics", Regex("""\bdiagnostics\b""").containsMatchIn(card))
        assertFalse("no raw scope name actions", Regex("""\bactions\b""").containsMatchIn(card))
        assertFalse("no raw scope name screen in raw list", card.contains("Permissions:"))

        // Approve (primary) and Deny forms keep paths, CSRF, id, and accessible descriptions including the code.
        assertTrue(card.contains("""action="/security/clients/approve""""))
        assertTrue(card.contains("""class="pill primary""""))
        assertTrue(card.contains("""action="/security/clients/deny""""))
        assertTrue(card.contains("""name="id" value="$reqId""""))
        assertTrue(card.contains("""aria-labelledby="ask-$reqId ask-$reqId-val""""))
        assertTrue(card.contains("""aria-describedby="ask-$reqId ask-$reqId-code ask-$reqId-val""""))

        // Under 1 minute remaining uses the short request-expiry text.
        f.now += 3 * 60_000L + 30_000L
        assertTrue(admin.get("/security").text().contains("Request expires in less than 1 min"))

        // Code sign-in (without Home Assistant): no Approve button, admin note in its place, Deny stays.
        val codeBrowser = f.Browser(remote = "192.0.2.78").also { b ->
            b.get("/")
            b.post("/manage/code", mapOf("next" to "/"))
            b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        }
        val codePage = codeBrowser.get("/security").text()
        val codeAskAt = codePage.indexOf("""<section class="ask"""")
        val codeCard = codePage.substring(codeAskAt, codePage.indexOf("</section>", codeAskAt))
        assertFalse("no Approve form without Home Assistant", codeCard.contains("""action="/security/clients/approve""""))
        assertTrue(codeCard.contains("Only a Home Assistant administrator can approve an API client. Sign in with Home Assistant to approve it."))
        assertTrue("Deny stays without Home Assistant", codeCard.contains("""action="/security/clients/deny""""))

        // Approved client list below also uses plain scope texts instead of raw scope names.
        assertEquals(303, admin.post("/security/clients/approve", mapOf("csrf" to admin.csrf(), "id" to reqId)).status)
        val after = admin.get("/security").text()
        assertFalse("approved request leaves pending cards", after.contains("""<section class="ask""""))
        val clientsAt = after.indexOf("<h2>API clients</h2>")
        assertTrue(clientsAt > 0)
        val clientsSection = after.substring(clientsAt, after.indexOf("</section>", clientsAt))
        assertTrue(clientsSection.contains("See the panel's health, settings and log; Reload, restart or identify the panel; Take pictures of the screen"))
        assertFalse(Regex("""\bdiagnostics\b""").containsMatchIn(clientsSection))
        assertFalse(Regex("""\bactions\b""").containsMatchIn(clientsSection))
    }

    @Test fun securityPendingClientsTwoRequestsAndMcpServiceWording() {
        val first = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "Claude Code").put("scopes", JSONArray(listOf("screen", "diagnostics"))),
        ))
        val second = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "T3 Code").put("scopes", JSONArray(listOf("settings", "diagnostics"))).put("service", ManageApi.MCP_SERVICE),
        ))

        val admin = f.Browser().also { it.signInWithHa() }
        val page = admin.get("/security").text()
        val cards = Regex("""<section class="ask"[\s\S]*?</section>""").findAll(page).map { it.value }.toList()
        assertEquals("two requests render one card each", 2, cards.size)
        val browsersAt = page.indexOf("Signed-in browsers")
        assertTrue("both cards sit before Signed-in browsers", page.lastIndexOf("""<section class="ask"""") < browsersAt)

        val mcpCard = cards.first { it.contains("T3 Code") }
        val apiCard = cards.first { it.contains("Claude Code") }
        assertTrue(mcpCard.contains("""<bdi class="nm">T3 Code</bdi> wants to use this panel through its MCP server"""))
        assertFalse("no raw lowercase mcp service id", Regex(""">\s*mcp\s*<""").containsMatchIn(mcpCard))
        assertTrue(mcpCard.contains("See the panel's health, settings and log"))
        assertTrue(mcpCard.contains("Change settings"))
        assertFalse(mcpCard.contains("Take pictures of the screen"))

        assertTrue(apiCard.contains("""<bdi class="nm">Claude Code</bdi> wants to manage this panel"""))
        assertTrue(apiCard.contains("Take pictures of the screen"))
        assertFalse(apiCard.contains("Change settings"))

        // Denying one leaves the other card intact.
        assertEquals(303, admin.post("/security/clients/deny", mapOf("csrf" to admin.csrf(), "id" to second.getString("request_id"))).status)
        val afterDeny = admin.get("/security").text()
        assertEquals(1, Regex("""<section class="ask"""").findAll(afterDeny).count())
        assertTrue(afterDeny.contains(first.getString("verification_code")))
        assertFalse(afterDeny.contains(second.getString("verification_code")))
    }

    @Test fun securityPendingClientHostileLongAndRtlNamesAreIsolatedAndSafe() {
        val xssName = """<script>alert(1)</script>"{{approve_html}}"""
        val bidiRtlName = "وكيل\u202Eالمنزل"
        val longName = "W".repeat(64)

        assertEquals(202, client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject().put("name", xssName).put("scopes", JSONArray(listOf("diagnostics")))).status)
        assertEquals(202, client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject().put("name", bidiRtlName).put("scopes", JSONArray(listOf("diagnostics")))).status)
        assertEquals(202, client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject().put("name", longName).put("scopes", JSONArray(listOf("diagnostics")))).status)
        assertEquals("names over 64 chars are rejected", 422, client().postJson(ManageApi.CLIENTS_ENROLL, JSONObject().put("name", "W".repeat(65)).put("scopes", JSONArray(listOf("diagnostics")))).status)

        val admin = f.Browser().also { it.signInWithHa() }
        val page = admin.get("/security").text()
        assertFalse("raw script tag never rendered", page.contains("<script>alert(1)</script>"))
        assertTrue(page.contains("""<bdi class="nm">&lt;script&gt;alert(1)&lt;/script&gt;&quot;{{approve_html}}</bdi> wants to manage this panel"""))
        assertFalse("bidi override character stripped", page.contains("\u202E"))
        assertTrue("RTL name isolated in <bdi>", page.contains("""<bdi class="nm">وكيلالمنزل</bdi> wants to manage this panel"""))
        assertTrue("64-char unbroken name preserved in <bdi>", page.contains("""<bdi class="nm">$longName</bdi>"""))

        // Direct ManagePages rendering caps over-length names, collapses Unicode line separators, and shows a foreign service id escaped and isolated.
        val direct = ManagePages(clock = { f.now }).security(
            s = f.status,
            v = ManagePages.Viewer("Alex", "csrf-1", homeAssistant = true),
            sessions = emptyList(),
            mine = "",
            notice = null,
            pendingClients = listOf(
                PendingEnrollments.PublicRequest(
                    id = "req-direct",
                    name = "Line1\u2028" + "X".repeat(120),
                    scopes = setOf(ManageScope.DIAGNOSTICS),
                    service = "custom-svc",
                    ttlMs = ClientStore.DEFAULT_TTL_MS,
                    verificationCode = "ABC-DEF",
                    remote = "192.0.2.77",
                    createdMs = f.now,
                    expiresMs = f.now + 5 * 60_000L,
                ),
            ),
        )
        assertTrue(direct.contains("wants to use another service on this panel"))
        assertTrue("foreign service id shown escaped and bidi-isolated", direct.contains("""Service: <bdi class="nm">custom-svc</bdi>"""))
        assertFalse("line separator collapsed", direct.contains("\u2028"))
        val renderedName = Regex("""<h2 id="ask-req-direct"><bdi class="nm">([^<]+)</bdi>""").find(direct)!!.groupValues[1]
        assertEquals("over-length name capped at 64 chars", 64, renderedName.length)
        assertTrue(renderedName.endsWith("…"))

        // Hostile foreign service id is also escaped and isolated.
        val hostileService = ManagePages(clock = { f.now }).security(
            s = f.status,
            v = ManagePages.Viewer("Alex", "csrf-1", homeAssistant = true),
            sessions = emptyList(),
            mine = "",
            notice = null,
            pendingClients = listOf(
                PendingEnrollments.PublicRequest(
                    id = "req-svc",
                    name = "Helper",
                    scopes = setOf(ManageScope.DIAGNOSTICS),
                    service = "<svc>\u202E",
                    ttlMs = 90L * 24 * 3600_000L,
                    verificationCode = "DEF-GHI",
                    remote = "192.0.2.77",
                    createdMs = f.now,
                    expiresMs = f.now + 5 * 60_000L,
                ),
            ),
        )
        assertTrue(hostileService.contains("""Service: <bdi class="nm">&lt;svc&gt;</bdi>"""))
        assertFalse(hostileService.contains("<svc>"))
        assertFalse(hostileService.contains("\u202E"))
        assertTrue(hostileService.contains("Access lasts 90 days"))

        // Names made only of zero-width or invisible format characters fall back to Unknown; real joiners inside words/emoji stay readable.
        fun renderName(raw: String): String {
            val html = ManagePages(clock = { f.now }).security(
                s = f.status,
                v = ManagePages.Viewer("Alex", "csrf-1", homeAssistant = true),
                sessions = emptyList(),
                mine = "",
                notice = null,
                pendingClients = listOf(
                    PendingEnrollments.PublicRequest(
                        id = "req-n",
                        name = raw,
                        scopes = setOf(ManageScope.DIAGNOSTICS),
                        service = ClientStore.DEFAULT_SERVICE,
                        ttlMs = 5 * 60_000L,
                        verificationCode = "JKL-MNP",
                        remote = "192.0.2.77",
                        createdMs = f.now,
                        expiresMs = f.now + 5 * 60_000L,
                    ),
                ),
            )
            assertTrue(html.contains("Access lasts 5 min"))
            return Regex("""<h2 id="ask-req-n"><bdi class="nm">([^<]+)</bdi>""").find(html)!!.groupValues[1]
        }
        for (invisible in listOf("\u200B\u200C\u200D\uFEFF", "\u2060\u00AD\u202E", "\u2800\u3164", "  \u200D  ")) {
            assertEquals("invisible-only name becomes Unknown", "Unknown", renderName(invisible))
        }
        assertEquals("Persian ZWNJ inside word kept", "می\u200Cخواهم", renderName("می\u200Cخواهم"))
        assertEquals("Hindi ZWJ inside word kept", "क्\u200Dष", renderName("क्\u200Dष"))
        assertEquals("Emoji ZWJ sequence kept", "👨\u200D👩\u200D👧", renderName("👨\u200D👩\u200D👧"))
    }

    @Test fun securityTwoPendingRequestsWithSameNameAndServiceHaveDistinctFormsAndCodeDescriptions() {
        val r1 = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "Claude Code").put("scopes", JSONArray(listOf("diagnostics"))).put("expires_in", 86_400),
        ))
        val r2 = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "Claude Code").put("scopes", JSONArray(listOf("diagnostics", "actions"))).put("expires_in", 90 * 86_400),
        ))
        val id1 = r1.getString("request_id")
        val code1 = r1.getString("verification_code")
        val id2 = r2.getString("request_id")
        val code2 = r2.getString("verification_code")

        val admin = f.Browser().also { it.signInWithHa() }
        val csrf = admin.csrf()
        val page = admin.get("/security").text()
        val cards = Regex("""<section class="ask"[\s\S]*?</section>""").findAll(page).map { it.value }.toList()
        assertEquals(2, cards.size)

        fun assertForm(card: String, action: String, expectedCsrf: String, expectedId: String, otherId: String, expectedCode: String) {
            val forms = Regex("""<form[^>]*action="$action"[^>]*>[\s\S]*?</form>""").findAll(card).map { it.value }.toList()
            assertEquals("one $action form in card $expectedId", 1, forms.size)
            val form = forms.single()
            assertTrue("form has CSRF token", form.contains("""<input type="hidden" name="csrf" value="$expectedCsrf">"""))
            val idInputs = Regex("""<input type="hidden" name="id" value="([^"]+)">""").findAll(form).map { it.groupValues[1] }.toList()
            assertEquals("form carries exactly its own id", listOf(expectedId), idInputs)
            assertFalse("form does not contain the other request's id", form.contains(otherId))
            assertTrue(
                "button aria-describedby includes heading and verification code",
                form.contains("""aria-describedby="ask-$expectedId ask-$expectedId-code ask-$expectedId-val""""),
            )
            assertTrue("code element id matches button description", card.contains("""id="ask-$expectedId-val" aria-labelledby="ask-$expectedId-code" dir="ltr">$expectedCode</code>"""))
        }

        val card1 = cards.single { it.contains(code1) }
        val card2 = cards.single { it.contains(code2) }
        assertTrue(card1.contains("Access lasts 1 day"))
        assertTrue(card2.contains("Access lasts 90 days"))
        assertForm(card1, "/security/clients/approve", csrf, id1, id2, code1)
        assertForm(card1, "/security/clients/deny", csrf, id1, id2, code1)
        assertForm(card2, "/security/clients/approve", csrf, id2, id1, code2)
        assertForm(card2, "/security/clients/deny", csrf, id2, id1, code2)

        // Code sign-in browser: no approve forms, each deny form has its own CSRF, id, and code description.
        val codeBrowser = f.Browser(remote = "192.0.2.78").also { b ->
            b.get("/")
            b.post("/manage/code", mapOf("next" to "/"))
            b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        }
        val codeCsrf = codeBrowser.csrf()
        val codeCards = Regex("""<section class="ask"[\s\S]*?</section>""").findAll(codeBrowser.get("/security").text()).map { it.value }.toList()
        assertEquals(2, codeCards.size)
        val cc1 = codeCards.single { it.contains(code1) }
        val cc2 = codeCards.single { it.contains(code2) }
        assertFalse(cc1.contains("""action="/security/clients/approve""""))
        assertFalse(cc2.contains("""action="/security/clients/approve""""))
        assertForm(cc1, "/security/clients/deny", codeCsrf, id1, id2, code1)
        assertForm(cc2, "/security/clients/deny", codeCsrf, id2, id1, code2)
    }

    @Test fun securityExpiredPendingRequestIsNotShownAndCannotBeApproved() {
        val enroll = json(client().postJson(
            ManageApi.CLIENTS_ENROLL,
            JSONObject().put("name", "Ephemeral Tool").put("scopes", JSONArray(listOf("diagnostics"))),
        ))
        val reqId = enroll.getString("request_id")
        val code = enroll.getString("verification_code")
        val admin = f.Browser().also { it.signInWithHa() }
        assertTrue(admin.get("/security").text().contains(code))

        // After enrollment expiry, Security omits the card and Approve fails with 404.
        f.now += PendingEnrollments.ENROLL_TTL_MS + 1_000L
        val afterExpiry = admin.get("/security").text()
        assertFalse(afterExpiry.contains("""<section class="ask""""))
        assertFalse(afterExpiry.contains(code))
        assertEquals(404, admin.post("/security/clients/approve", mapOf("csrf" to admin.csrf(), "id" to reqId)).status)
        assertTrue(f.clients.list(f.haBase).isEmpty())

        // Direct ManagePages rendering also omits an already-expired request.
        val direct = ManagePages(clock = { f.now }).security(
            s = f.status,
            v = ManagePages.Viewer("Alex", "csrf-1", homeAssistant = true),
            sessions = emptyList(),
            mine = "",
            notice = null,
            pendingClients = listOf(
                PendingEnrollments.PublicRequest(
                    id = "req-expired",
                    name = "Too Late",
                    scopes = setOf(ManageScope.DIAGNOSTICS),
                    service = ClientStore.DEFAULT_SERVICE,
                    ttlMs = ClientStore.DEFAULT_TTL_MS,
                    verificationCode = "ZZZ-999",
                    remote = "192.0.2.77",
                    createdMs = f.now - 10 * 60_000L,
                    expiresMs = f.now,
                ),
            ),
        )
        assertFalse("expired request not rendered", direct.contains("""<section class="ask""""))
        assertFalse(direct.contains("ZZZ-999"))
    }
}
