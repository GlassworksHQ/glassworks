/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * End-to-end loopback HTTP integration tests for [McpHttpServer], [McpProtocol], [McpTools], and [ManageApiClient].
 *
 * Runs a real loopback Manage API stub (enforcing service binding, scopes, revocation, confirmations, per-panel
 * protections, idempotency, timeouts, redaction, and Intercom video diagnostics) behind a real loopback MCP HTTP
 * server and drives it over real TCP sockets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpServerTest {

    private lateinit var manage: FakeManageLoopback
    private lateinit var mcpServer: McpHttpServer
    private lateinit var mcpProtocol: McpProtocol
    private var nowMs = 1_763_000_000_000L

    @Before fun setUp() {
        manage = FakeManageLoopback()
        manage.start()
        val docs = McpToolDocs.parse(File("src/main/shard/assets/tools.json").readText())
        val client = ManageApiClient(managePort = manage.port, connectTimeoutMs = 1_000, readTimeoutMs = 1_000)
        mcpProtocol = McpProtocol(
            bridge = client,
            ownHosts = { setOf("127.0.0.1", "localhost", "::1", "192.0.2.40", "panel.local") },
            tools = McpTools(docs),
            clock = { nowMs },
        )
        mcpServer = McpHttpServer(port = 0, handler = mcpProtocol::handle, bindAddress = InetAddress.getLoopbackAddress())
        mcpServer.start()
    }

    @After fun tearDown() {
        mcpServer.stop()
        manage.stop()
    }

    // ------------------------------------------------------------------ Service binding, HA token block & Host/Origin checks

    @Test fun rejectsMissingOrNonClientTokensAndEnforcesServiceBinding() {
        val manageToken = manage.enroll("CLI", "manage-api", setOf("diagnostics", "settings"))
        val mcpToken = manage.enroll("MCP", "mcp", setOf("diagnostics"))
        val enc = Base64.getUrlEncoder().withoutPadding()
        val haJwt = listOf("""{"alg":"HS256"}""", """{"sub":"admin"}""", "test-sig")
            .joinToString(".") { enc.encodeToString(it.toByteArray(Charsets.UTF_8)) }

        // Missing auth -> 401 + WWW-Authenticate without touching Manage API.
        val noAuth = rawMcp("POST", "/mcp", initializeBody(), auth = null)
        assertEquals(401, noAuth.status)
        assertEquals(
            "Bearer resource_metadata=\"http://127.0.0.1:${mcpServer.localPort}/.well-known/oauth-protected-resource/mcp\"",
            noAuth.headers["www-authenticate"],
        )
        assertEquals(0, manage.requests.size)

        // HA admin JWT is refused BEFORE calling Manage API (never forwarded through shard).
        val jwtAttempt = rawMcp("POST", "/mcp", initializeBody(), auth = haJwt)
        assertEquals(401, jwtAttempt.status)
        assertEquals(0, manage.requests.size)

        // A manage-api token is rejected by Core with 403 service_mismatch.
        val wrongService = rawMcp("POST", "/mcp", initializeBody(), auth = manageToken)
        assertEquals(403, wrongService.status)
        assertEquals("service_mismatch", JSONObject(wrongService.text()).getString("code"))
        assertEquals(0, mcpProtocol.activeSessionCount)

        // An mcp-bound token succeeds and sends X-Glassworks-Service: mcp on loopback.
        val ok = rawMcp("POST", "/mcp", initializeBody(), auth = mcpToken)
        assertEquals(200, ok.status)
        assertNotNull(ok.headers["mcp-session-id"])
        assertEquals("mcp", manage.requests.last().headers["x-glassworks-service"])
        assertEquals(1, mcpProtocol.activeSessionCount)
    }

    @Test fun saysWhereToSignInWithoutAToken() {
        for (path in listOf("/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource")) {
            val r = rawMcp("GET", path, "", auth = null, host = "192.0.2.40:8100")
            assertEquals(200, r.status)
            val o = JSONObject(r.text())
            assertEquals("http://192.0.2.40:8100/mcp", o.getString("resource"))
            assertEquals("Core's, at the same address", "http://192.0.2.40:8099", o.getJSONArray("authorization_servers").getString(0))
        }
        assertEquals(403, rawMcp("GET", "/.well-known/oauth-protected-resource", "", auth = null, host = "evil.example").status)
        assertEquals("another server's document isn't here", 404, rawMcp("GET", "/.well-known/oauth-authorization-server", "", auth = null).status)
        assertEquals(0, manage.requests.size)
    }

    @Test fun aBrowserPageCanReadWhereToSignIn() {
        val page = mapOf("Origin" to "http://localhost:6274")
        val refused = rawMcp("POST", "/mcp", initializeBody(), auth = null, extraHeaders = page)
        assertEquals(401, refused.status)
        assertTrue(refused.headers["access-control-expose-headers"]!!.split(",").contains("WWW-Authenticate"))
        val asked = rawMcp("OPTIONS", "/.well-known/oauth-protected-resource/mcp", "", auth = null, extraHeaders = page + ("Access-Control-Request-Method" to "GET"))
        assertEquals(204, asked.status)
        assertTrue(asked.headers["access-control-allow-methods"]!!.split(",").contains("GET"))
    }

    @Test fun aRenewedTokenWaitsWhileCoreIsBusy() {
        val old = manage.enroll("App", "mcp", setOf("diagnostics"))
        val session = initialize(old)
        val next = manage.renew(old)
        val ping = JSONObject().put("jsonrpc", "2.0").put("id", 3).put("method", "ping").toString()
        manage.nextSelfStatus = 503
        val asked = manage.requests.size
        assertEquals("not a mismatch: the client tries again", 503, rawMcp("POST", "/mcp", ping, auth = next, sessionId = session).status)
        assertEquals("Core is asked once", asked + 1, manage.requests.size)
        assertEquals(200, rawMcp("POST", "/mcp", ping, auth = next, sessionId = session).status)
    }

    @Test fun aRenewedTokenKeepsItsSession() {
        val old = manage.enroll("App", "mcp", setOf("diagnostics"))
        val session = rawMcp("POST", "/mcp", initializeBody(), auth = old).headers["mcp-session-id"]!!
        val ping = JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "ping").toString()
        val next = manage.renew(old)
        val late = rawMcp("POST", "/mcp", ping, auth = old, sessionId = session)
        assertEquals(401, late.status)
        assertTrue("told to renew", late.headers["www-authenticate"]!!.contains("resource_metadata"))
        assertEquals("the session waits for that", 1, mcpProtocol.activeSessionCount)
        assertEquals(200, rawMcp("POST", "/mcp", ping, auth = next, sessionId = session).status)
        assertEquals("another client's token still can't use it", 403,
            rawMcp("POST", "/mcp", ping, auth = manage.enroll("Other", "mcp", setOf("diagnostics")), sessionId = session).status)
        manage.revoke(next)
        assertEquals(401, rawMcp("POST", "/mcp", ping, auth = next, sessionId = session).status)
        assertEquals("a revoked client's session ends", 0, mcpProtocol.activeSessionCount)
    }

    @Test fun aRefusedNewTokenCountsOnce() {
        val old = manage.enroll("App", "mcp", setOf("diagnostics"))
        val session = initialize(old)
        val next = manage.renew(old)
        manage.revoke(next)
        val ping = JSONObject().put("jsonrpc", "2.0").put("id", 4).put("method", "ping").toString()
        val (asked, failed) = manage.requests.size to mcpProtocol.authFailures
        assertEquals(401, rawMcp("POST", "/mcp", ping, auth = next, sessionId = session).status)
        assertEquals(asked + 1, manage.requests.size)
        assertEquals(failed + 1, mcpProtocol.authFailures)
    }

    @Test fun enforcesStrictHostOriginAndStatelessMethods() {
        val token = manage.enroll("MCP", "mcp", setOf("diagnostics"))

        // DNS rebinding Host rejected with 403.
        val badHost = rawMcp("POST", "/mcp", initializeBody(), auth = token, host = "evil.example:${mcpServer.localPort}")
        assertEquals(403, badHost.status)
        assertEquals("host_not_allowed", JSONObject(badHost.text()).getString("code"))

        // Public Origin and Origin: null rejected with 403.
        val publicOrigin = rawMcp("POST", "/mcp", initializeBody(), auth = token, extraHeaders = mapOf("Origin" to "https://evil.example"))
        assertEquals(403, publicOrigin.status)
        assertEquals("origin_not_allowed", JSONObject(publicOrigin.text()).getString("code"))
        val nullOrigin = rawMcp("POST", "/mcp", initializeBody(), auth = token, extraHeaders = mapOf("Origin" to "null"))
        assertEquals(403, nullOrigin.status)

        // Local Origin allowed.
        val localOrigin = rawMcp("POST", "/mcp", initializeBody(), auth = token, extraHeaders = mapOf("Origin" to "http://localhost:3000"))
        assertEquals(200, localOrigin.status)

        // GET /mcp returns 405 (stateless JSON-RPC, no SSE).
        val getMcp = rawMcp("GET", "/mcp", "", auth = token)
        assertEquals(405, getMcp.status)
        assertTrue(getMcp.headers["allow"].orEmpty().contains("POST"))

        // Unknown path returns 404.
        assertEquals(404, rawMcp("POST", "/other", initializeBody(), auth = token).status)
    }

    // ------------------------------------------------------------------ Session lifecycle, hijacking & instant revocation

    @Test fun anOlderCoreLeavesTheServerWithoutATitle() {
        manage.model = null
        val init = rawMcp("POST", "/mcp", initializeBody(), auth = manage.enroll("Agent", "mcp", setOf("diagnostics")))
        assertFalse(JSONObject(init.text()).getJSONObject("result").getJSONObject("serverInfo").has("title"))
    }

    @Test fun sessionLifecycleHijackProtectionAndInstantRevocation() {
        val tokenA = manage.enroll("Agent A", "mcp", setOf("diagnostics"))
        val tokenB = manage.enroll("Agent B", "mcp", setOf("diagnostics"))

        val init = rawMcp("POST", "/mcp", initializeBody(), auth = tokenA)
        assertEquals(200, init.status)
        val sessionId = init.headers["mcp-session-id"]!!
        val initJson = JSONObject(init.text()).getJSONObject("result")
        assertEquals("2025-06-18", initJson.getString("protocolVersion"))
        assertEquals("glassworks-mcp", initJson.getJSONObject("serverInfo").getString("name"))
        assertEquals("clients list it by the panel's model", "Panel Hub S1 Plus (Glassworks)", initJson.getJSONObject("serverInfo").getString("title"))

        // notifications/initialized returns 202 Accepted.
        val notif = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized").toString(),
            auth = tokenA,
            sessionId = sessionId,
        )
        assertEquals(202, notif.status)

        // ping succeeds.
        val ping = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "ping").toString(),
            auth = tokenA,
            sessionId = sessionId,
        )
        assertEquals(200, ping.status)
        assertEquals(2, JSONObject(ping.text()).getInt("id"))

        // Client B cannot hijack Client A's session.
        val hijack = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 3).put("method", "ping").toString(),
            auth = tokenB,
            sessionId = sessionId,
        )
        assertEquals(403, hijack.status)
        assertEquals("session_mismatch", JSONObject(hijack.text()).getString("code"))

        // DELETE /mcp tears down the session immediately.
        val del = rawMcp("DELETE", "/mcp", "", auth = tokenA, sessionId = sessionId)
        assertEquals(204, del.status)
        assertEquals(0, mcpProtocol.activeSessionCount)

        val afterDelete = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 4).put("method", "ping").toString(),
            auth = tokenA,
            sessionId = sessionId,
        )
        assertEquals(404, afterDelete.status)

        // Revoking token immediately kills active sessions on next call.
        val session2 = initialize(tokenA)
        manage.revoke(tokenA)
        val afterRevoke = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 5).put("method", "ping").toString(),
            auth = tokenA,
            sessionId = session2,
        )
        assertEquals(401, afterRevoke.status)
        assertEquals("token_revoked", JSONObject(afterRevoke.text()).getString("code"))
        assertEquals(0, mcpProtocol.activeSessionCount)
    }

    // ------------------------------------------------------------------ Dynamic tools/list respecting scopes & capabilities

    @Test fun toolsListRespectsBothTokenScopesAndPanelCapabilities() {
        // 1. Read-only diagnostics token -> ONLY the 6 diagnostics tools.
        val roToken = manage.enroll("ReadOnly", "mcp", setOf("diagnostics"))
        val roSession = initialize(roToken)
        assertEquals(
            setOf(
                "panel_health",
                "panel_capabilities",
                "panel_diagnostics",
                "panel_logs",
                "panel_settings",
                "preview_setting_change",
            ),
            listToolNames(roToken, roSession),
        )

        // 2. Full-scope token on a full panel -> all 11 tools.
        val fullToken = manage.enroll("Full", "mcp", setOf("diagnostics", "settings", "actions", "software", "screen"))
        val fullSession = initialize(fullToken)
        assertEquals(
            setOf(
                "panel_health",
                "panel_capabilities",
                "panel_diagnostics",
                "panel_logs",
                "panel_settings",
                "preview_setting_change",
                "apply_setting_change",
                "run_panel_action",
                "identify_panel",
                "install_official_shard",
                "capture_screen",
            ),
            listToolNames(fullToken, fullSession),
        )

        // 3. Headless + Play panel (no screen, no shards API) hides screen, identify, and shard install even for full-scope token!
        manage.hasScreen = false
        manage.hasShardsApi = false
        val restrictedTools = listToolNames(fullToken, fullSession)
        assertFalse("capture_screen hidden when no screen", "capture_screen" in restrictedTools)
        assertFalse("identify_panel hidden when no screen", "identify_panel" in restrictedTools)
        assertFalse("install_official_shard hidden on Play build", "install_official_shard" in restrictedTools)
        assertTrue("run_panel_action still available", "run_panel_action" in restrictedTools)

        // 4. Actions-only token (no diagnostics scope) reads Core's operations matrix on /clients/self,
        //    so unavailable capabilities (screen/reboot) are still hidden without diagnostics scope.
        manage.hasScreen = false
        manage.canReboot = false
        val actionsToken = manage.enroll("ActionsOnly", "mcp", setOf("actions"))
        val actionsSession = initialize(actionsToken)
        assertEquals(setOf("run_panel_action"), listToolNames(actionsToken, actionsSession))
        assertEquals(setOf("reload", "restart"), actionEnumFor(actionsToken, actionsSession))
        manage.hasScreen = true
        manage.canReboot = true
        assertEquals(setOf("run_panel_action", "identify_panel"), listToolNames(actionsToken, actionsSession))
        assertEquals(setOf("reload", "restart", "reboot"), actionEnumFor(actionsToken, actionsSession))

        // 4b. Software-only token (no diagnostics scope) hides install/install-frame/install_official_shard when unavailable.
        manage.hasShardsApi = false
        manage.canInstallUpdate = false
        manage.canInstallFrame = false
        val swOnlyToken = manage.enroll("SoftwareNoDiag", "mcp", setOf("software"))
        val swOnlySession = initialize(swOnlyToken)
        assertEquals(setOf("run_panel_action"), listToolNames(swOnlyToken, swOnlySession))
        assertEquals(setOf("update"), actionEnumFor(swOnlyToken, swOnlySession))
        manage.hasShardsApi = true
        manage.canInstallUpdate = true
        manage.canInstallFrame = true
        assertEquals(setOf("run_panel_action", "install_official_shard"), listToolNames(swOnlyToken, swOnlySession))
        assertEquals(setOf("update", "install", "install-frame"), actionEnumFor(swOnlyToken, swOnlySession))

        // 5. Software-only token advertises both install_official_shard and run_panel_action (update/install/install-frame).
        manage.hasShardsApi = true
        val swToken = manage.enroll("SoftwareOnly", "mcp", setOf("diagnostics", "software"))
        val swSession = initialize(swToken)
        val swTools = listToolNames(swToken, swSession)
        assertTrue("install_official_shard present", "install_official_shard" in swTools)
        assertTrue("run_panel_action present for software update actions", "run_panel_action" in swTools)

        // 6. Action enum follows Core's #4877 capabilities (reboot, install-frame) and never exposes HA-admin-only setup actions.
        val fullActionEnum = actionEnumFor(fullToken, fullSession)
        assertEquals(setOf("reload", "restart", "reboot", "update", "install", "install-frame"), fullActionEnum)
        assertFalse("open-setup" in fullActionEnum)
        assertFalse("close-setup" in fullActionEnum)

        manage.canReboot = false
        manage.canInstallFrame = false
        assertEquals(setOf("reload", "restart", "update", "install"), actionEnumFor(fullToken, fullSession))
        manage.canReboot = true
        manage.canInstallFrame = true

        // Setup actions remain rejected by Core even if invoked directly.
        val openSetup = callTool(fullToken, fullSession, "run_panel_action", JSONObject().put("action", "open-setup"))
        assertTrue(openSetup.getBoolean("isError"))
        assertEquals("ha_admin_required", openSetup.getJSONObject("structuredContent").getString("code"))
        val rebootOk = callTool(fullToken, fullSession, "run_panel_action", JSONObject().put("action", "reboot"))
        assertFalse(rebootOk.getBoolean("isError"))
        val frameOk = callTool(swToken, swSession, "run_panel_action", JSONObject().put("action", "install-frame"))
        assertFalse(frameOk.getBoolean("isError"))
    }

    // ------------------------------------------------------------------ Read-only block, Intercom diagnostics & redaction

    @Test fun readOnlyClientDiagnosesIntercomAudioWithoutVideoAndCannotWriteOrAct() {
        val roToken = manage.enroll("IntercomDiag", "mcp", setOf("diagnostics"))
        val sessionId = initialize(roToken)

        // Diagnose Intercom audio-without-video via panel_diagnostics(shard="intercom").
        val diagRes = callTool(roToken, sessionId, "panel_diagnostics", JSONObject().put("shard", "intercom"))
        assertFalse(diagRes.getBoolean("isError"))
        val diagPayload = diagRes.getJSONObject("structuredContent")
        val intercom = diagPayload.getJSONArray("shards").getJSONObject(0)
        assertEquals("intercom", intercom.getString("id"))
        val fields = intercom.getJSONObject("diagnostics").getJSONObject("fields")
        assertEquals("registered", fields.getString("sip_registration"))
        assertEquals("true", fields.getString("audio_established"))
        assertEquals("true", fields.getString("video_offered"))
        assertEquals("42", fields.getString("video_packets_received"))
        assertEquals("42", fields.getString("video_packets_dropped"))
        assertEquals("false", fields.getString("video_first_frame_displayed"))
        assertEquals("packets_dropped", fields.getString("video_diagnosis"))

        // Redaction: no token or secret leaks in diagnostics or logs.
        val logsRes = callTool(roToken, sessionId, "panel_logs", JSONObject().put("level", "info").put("limit", 10))
        assertFalse(logsRes.getBoolean("isError"))
        assertFalse(logsRes.toString().contains(roToken))
        assertFalse(diagPayload.toString().contains(roToken))

        // Read-only client attempting writes, actions, shard install, or screen capture directly is blocked by Core.
        for ((tool, args) in listOf(
            "apply_setting_change" to JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60"),
            "run_panel_action" to JSONObject().put("action", "restart"),
            "identify_panel" to JSONObject().put("name", "Hall"),
            "install_official_shard" to JSONObject().put("id", "photos").put("offer", "Install Photos 1.2.0").put("uses", "Network"),
            "capture_screen" to JSONObject().put("size", "small"),
        )) {
            val res = callTool(roToken, sessionId, tool, args)
            assertTrue("$tool must fail for read-only client", res.getBoolean("isError"))
            assertEquals("insufficient_scope", res.getJSONObject("structuredContent").getString("code"))
        }
        assertEquals(120, manage.idleSeconds)
        assertTrue(manage.ranActions.isEmpty())
    }

    // ------------------------------------------------------------------ Preview -> Apply -> Read-back, confirmations, policy & screen

    @Test fun previewApplyIdempotencyConfirmationsProtectedSettingsAndScreenCapture() {
        val token = manage.enroll("AdminAgent", "mcp", setOf("diagnostics", "settings", "actions", "software", "screen"))
        val sessionId = initialize(token)

        // 1. Preview does not mutate state.
        val pv = callTool(
            token, sessionId, "preview_setting_change",
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60"),
        )
        assertFalse(pv.getBoolean("isError"))
        assertEquals("ready", pv.getJSONObject("structuredContent").getString("status"))
        assertEquals(120, manage.idleSeconds)

        // 2. Apply sends Idempotency-Key (auto-generated when omitted), mutates state, and panel_settings reads back.
        val applied = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60"),
        )
        assertFalse(applied.getBoolean("isError"))
        assertEquals("applied", applied.getJSONObject("structuredContent").getString("status"))
        assertEquals(60, manage.idleSeconds)
        val autoIdemHeader = manage.requests.last().headers["idempotency-key"]
        assertTrue("auto Idempotency-Key sent", !autoIdemHeader.isNullOrBlank() && autoIdemHeader.startsWith("mcp-"))

        val readBack = callTool(token, sessionId, "panel_settings", JSONObject().put("section", "screen").put("key", "Turn off when idle"))
        assertFalse(readBack.getBoolean("isError"))
        val item = readBack.getJSONObject("structuredContent").getJSONArray("sections").getJSONObject(0).getJSONArray("items").getJSONObject(0)
        assertEquals("60", item.getString("value"))

        // 3. Explicit idempotency_key replays safely without double-applying.
        val apply1 = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "30").put("idempotency_key", "req-30-a"),
        )
        assertFalse(apply1.getBoolean("isError"))
        assertEquals(1, manage.applyCountFor("30"))
        val apply2 = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "30").put("idempotency_key", "req-30-a"),
        )
        assertFalse(apply2.getBoolean("isError"))
        assertTrue(apply2.getJSONObject("structuredContent").getBoolean("replayed"))
        assertEquals(1, manage.applyCountFor("30"))

        // 4. Confirmation-gated change surfaces confirmation_required without auto-confirming.
        val needsConfirm = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "radio").put("key", "on").put("value", "off"),
        )
        assertTrue(needsConfirm.getBoolean("isError"))
        val confirmBody = needsConfirm.getJSONObject("structuredContent")
        assertEquals("confirmation_required", confirmBody.getString("code"))
        val answerToken = confirmBody.getJSONObject("ask").getString("id")
        assertTrue("radio stayed on without explicit confirmation", manage.radioOn)

        // Only after explicit caller confirmation does it apply.
        val confirmed = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "radio").put("key", "on").put("value", "off").put("answer", answerToken),
        )
        assertFalse(confirmed.getBoolean("isError"))
        assertFalse(manage.radioOn)

        // 5. Protected settings (perPanel / relay / Wi-Fi / credentials) surface panel_step_required without changing.
        val relayBlocked = callTool(
            token, sessionId, "apply_setting_change",
            JSONObject().put("section", "relay").put("key", "Front door lock").put("value", "on"),
        )
        assertTrue(relayBlocked.getBoolean("isError"))
        assertEquals("per_panel_protected", relayBlocked.getJSONObject("structuredContent").getString("code"))
        assertTrue(relayBlocked.getJSONObject("structuredContent").getBoolean("panel_step_required"))

        // 6. Screen capture returns MCP image content block + asleep metadata.
        val shot = callTool(token, sessionId, "capture_screen", JSONObject().put("size", "small"))
        assertFalse(shot.getBoolean("isError"))
        val content = shot.getJSONArray("content")
        assertEquals("image", content.getJSONObject(0).getString("type"))
        assertEquals("image/jpeg", content.getJSONObject(0).getString("mimeType"))
        assertEquals(
            Base64.getEncoder().encodeToString(FakeManageLoopback.SAMPLE_JPEG),
            content.getJSONObject(0).getString("data"),
        )
        assertFalse(shot.getJSONObject("structuredContent").getBoolean("asleep"))
    }

    // ------------------------------------------------------------------ Timeouts

    @Test fun upstreamManageTimeoutReturnsCleanErrorWithoutLeakingToken() {
        val token = manage.enroll("SlowTest", "mcp", setOf("diagnostics"))
        val sessionId = initialize(token)
        manage.delayNextMs = 1_500L

        val res = callTool(token, sessionId, "panel_health", JSONObject())
        assertTrue(res.getBoolean("isError"))
        assertEquals("upstream_timeout", res.getJSONObject("structuredContent").getString("code"))
        assertFalse("raw token never echoed", res.toString().contains(token))
    }

    // ------------------------------------------------------------------ HTTP hardening, JSON-RPC edge cases & per-client session quota

    @Test fun httpHardeningProtocolEdgeCasesAndPerClientSessionCap() {
        val tokenA = manage.enroll("ClientA", "mcp", setOf("diagnostics", "settings"))
        val tokenB = manage.enroll("ClientB", "mcp", setOf("diagnostics"))
        val sessionA = initialize(tokenA)

        // 204 DELETE response must omit Content-Length per RFC 9110.
        val delSession = initialize(tokenB)
        val delRes = rawMcp("DELETE", "/mcp", "", auth = tokenB, sessionId = delSession)
        assertEquals(204, delRes.status)
        assertFalse("204 must not send Content-Length", "content-length" in delRes.headers)

        // Duplicate Content-Length and Host headers are rejected with 400.
        assertEquals(
            400,
            rawWire("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nContent-Length: 0\r\n\r\n").status,
        )
        assertEquals(
            400,
            rawWire("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nContent-Length: 2\r\nContent-Length: 2\r\n\r\n{}").status,
        )
        // Transfer-Encoding: chunked is rejected with 400.
        assertEquals(
            400,
            rawWire("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n").status,
        )
        // Oversized body is rejected with 413.
        assertEquals(
            413,
            rawWire("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nContent-Length: 70000\r\n\r\n").status,
        )
        // Missing Content-Type on POST /mcp returns 415.
        val noCt = rawWire("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${mcpServer.localPort}\r\nAuthorization: Bearer $tokenA\r\nContent-Length: 2\r\n\r\n{}")
        assertEquals(415, noCt.status)

        // Expect: 100-continue receives 100 CONTINUE followed by 200 OK.
        val pingBody = JSONObject().put("jsonrpc", "2.0").put("id", 77).put("method", "ping").toString()
        val expectRaw = rawWireBytes(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:${mcpServer.localPort}\r\n" +
                "Authorization: Bearer $tokenA\r\n" +
                "MCP-Session-Id: $sessionA\r\n" +
                "Content-Type: application/json\r\n" +
                "Expect: 100-continue\r\n" +
                "Content-Length: ${pingBody.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n" + pingBody,
        ).toString(Charsets.UTF_8)
        assertTrue("100 Continue written", expectRaw.startsWith("HTTP/1.1 100 "))
        assertTrue("followed by 200 OK", expectRaw.contains("HTTP/1.1 200 "))

        // Unknown tool arguments and non-object arguments return JSON-RPC -32602.
        val unknownArg = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 80).put("method", "tools/call")
                .put("params", JSONObject().put("name", "panel_health").put("arguments", JSONObject().put("bogus", 1))).toString(),
            auth = tokenA,
            sessionId = sessionA,
        )
        assertEquals(-32602, JSONObject(unknownArg.text()).getJSONObject("error").getInt("code"))

        val nonObjArgs = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 81).put("method", "tools/call")
                .put("params", JSONObject().put("name", "panel_health").put("arguments", JSONArray())).toString(),
            auth = tokenA,
            sessionId = sessionA,
        )
        assertEquals(-32602, JSONObject(nonObjArgs.text()).getJSONObject("error").getInt("code"))

        // Idempotency keys aligned with Core accept '/' and length 128.
        val slashKey = "ns/" + "a".repeat(125)
        val slashRes = callTool(
            tokenA, sessionA, "apply_setting_change",
            JSONObject().put("section", "screen").put("key", "Turn off when idle").put("value", "60").put("idempotency_key", slashKey),
        )
        assertFalse(slashRes.getBoolean("isError"))

        // JSON-RPC 2.0 batching works (2025-03-26 compatibility).
        val batch = JSONArray()
            .put(JSONObject().put("jsonrpc", "2.0").put("id", 90).put("method", "ping"))
            .put(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"))
            .put(JSONObject().put("jsonrpc", "2.0").put("id", 91).put("method", "ping"))
        val batchRes = rawMcp("POST", "/mcp", batch.toString(), auth = tokenA, sessionId = sessionA)
        assertEquals(200, batchRes.status)
        val batchOut = JSONArray(batchRes.text())
        assertEquals(2, batchOut.length())
        assertEquals(90, batchOut.getJSONObject(0).getInt("id"))
        assertEquals(91, batchOut.getJSONObject(1).getInt("id"))

        // Batch without session returns transport 400 missing_session rather than embedding a non-JSON-RPC object in a 200 array.
        val noSessBatch = rawMcp("POST", "/mcp", batch.toString(), auth = tokenA, sessionId = null)
        assertEquals(400, noSessBatch.status)
        assertEquals("missing_session", JSONObject(noSessBatch.text()).getString("code"))

        // Early tools/call parameter errors still verify Core auth so revoked tokens get 401 and drop their session.
        val revokedToken = manage.enroll("SoonRevoked", "mcp", setOf("diagnostics"))
        val revokedSession = initialize(revokedToken)
        manage.revoke(revokedToken)
        val missingNameRevoked = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 92).put("method", "tools/call").put("params", JSONObject()).toString(),
            auth = revokedToken,
            sessionId = revokedSession,
        )
        assertEquals(401, missingNameRevoked.status)
        assertEquals("token_revoked", JSONObject(missingNameRevoked.text()).getString("code"))

        // Per-client session cap: client B churning initialize cannot evict client A's active session.
        repeat(McpProtocol.MAX_SESSIONS + 2) { initialize(tokenB) }
        val pingA = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 99).put("method", "ping").toString(),
            auth = tokenA,
            sessionId = sessionA,
        )
        assertEquals("Client A session survived Client B churn", 200, pingA.status)
    }

    @Test fun upstreamCore503PreservesActiveSession() {
        val token = manage.enroll("Resilient", "mcp", setOf("diagnostics"))
        val sessionId = initialize(token)
        assertEquals(1, mcpProtocol.activeSessionCount)

        // Simulate transient Core 503 (e.g., Core HTTP pool full): MCP returns 503 and preserves the valid session.
        manage.nextSelfStatus = 503
        val busyPing = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 101).put("method", "ping").toString(),
            auth = token,
            sessionId = sessionId,
        )
        assertEquals(503, busyPing.status)
        assertEquals("session must survive transient Core 503", 1, mcpProtocol.activeSessionCount)

        // Once Core recovers, the exact same session keeps working cleanly.
        val recoveredPing = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 102).put("method", "ping").toString(),
            auth = token,
            sessionId = sessionId,
        )
        assertEquals(200, recoveredPing.status)
        assertEquals(102, JSONObject(recoveredPing.text()).getInt("id"))
    }

    @Test fun stalledResponseWriteTimesOutAndFreesWorker() {
        val bigPayload = ByteArray(16 * 1024 * 1024) { 'x'.code.toByte() }
        val bigStarted = java.util.concurrent.CountDownLatch(1)
        val server = McpHttpServer(
            port = 0,
            handler = { req ->
                if (req.path == "/big") {
                    bigStarted.countDown()
                    McpHttpResponse(200, mapOf("Content-Type" to "application/octet-stream"), bigPayload)
                } else {
                    McpHttpResponse.json(200, """{"ok":true}""")
                }
            },
            bindAddress = InetAddress.getLoopbackAddress(),
            requestDeadlineMs = 300L,
            workers = 1,
            queued = 1,
        )
        server.start()
        try {
            // Open a stalled client that requests a 16 MiB body and never reads from the socket.
            val stalled = Socket() // nosemgrep
            stalled.receiveBufferSize = 4096
            stalled.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), 2_000)
            try {
                stalled.getOutputStream().write("GET /big HTTP/1.1\r\nHost: 127.0.0.1:${server.localPort}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                stalled.getOutputStream().flush()
                assertTrue("big request reached worker", bigStarted.await(2, java.util.concurrent.TimeUnit.SECONDS))

                // Immediately send /fast on the 1-worker server: it can only complete with 200 once the watchdog aborts /big's stalled write.
                val startNs = System.nanoTime()
                val res = Socket(InetAddress.getLoopbackAddress(), server.localPort).use { sock -> // nosemgrep
                    sock.soTimeout = 4_000
                    sock.getOutputStream().write("GET /fast HTTP/1.1\r\nHost: 127.0.0.1:${server.localPort}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    sock.getOutputStream().flush()
                    readHttpResponse(sock.getInputStream())
                }
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertEquals("single worker must be freed after write deadline expires", 200, res.status)
                assertTrue("watchdog should fire near 300ms deadline, not hang (took ${elapsedMs}ms)", elapsedMs < 3_000L)
            } finally {
                runCatching { stalled.close() }
            }
        } finally {
            server.stop()
        }
    }

    private fun rawWire(requestText: String): RawHttpResult =
        readHttpResponse(rawWireBytes(requestText).inputStream())

    private fun rawWireBytes(requestText: String): ByteArray =
        Socket(InetAddress.getLoopbackAddress(), mcpServer.localPort).use { sock -> // nosemgrep
            sock.soTimeout = 3_000
            val out = sock.getOutputStream()
            out.write(requestText.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            sock.getInputStream().readBytes()
        }

    // ------------------------------------------------------------------ Helpers

    private fun initializeBody() = JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", 1)
        .put("method", "initialize")
        .put("params", JSONObject().put("protocolVersion", "2025-06-18").put("clientInfo", JSONObject().put("name", "test-client").put("version", "1.0")))
        .toString()

    private fun initialize(token: String): String {
        val r = rawMcp("POST", "/mcp", initializeBody(), auth = token)
        assertEquals(r.text(), 200, r.status)
        return r.headers["mcp-session-id"]!!
    }

    private fun listToolNames(token: String, sessionId: String): Set<String> {
        val arr = listToolsArray(token, sessionId)
        return (0 until arr.length()).mapTo(HashSet()) { arr.getJSONObject(it).getString("name") }
    }

    private fun listToolsArray(token: String, sessionId: String): JSONArray {
        val r = rawMcp(
            "POST", "/mcp",
            JSONObject().put("jsonrpc", "2.0").put("id", 10).put("method", "tools/list").toString(),
            auth = token,
            sessionId = sessionId,
        )
        assertEquals(r.text(), 200, r.status)
        return JSONObject(r.text()).getJSONObject("result").getJSONArray("tools")
    }

    private fun actionEnumFor(token: String, sessionId: String): Set<String> {
        val arr = listToolsArray(token, sessionId)
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            if (t.getString("name") == "run_panel_action") {
                val enumArr = t.getJSONObject("inputSchema")
                    .getJSONObject("properties")
                    .getJSONObject("action")
                    .getJSONArray("enum")
                return (0 until enumArr.length()).mapTo(HashSet()) { enumArr.getString(it) }
            }
        }
        return emptySet()
    }

    private fun callTool(token: String, sessionId: String, name: String, args: JSONObject): JSONObject {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 20)
            .put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", args))
            .toString()
        val r = rawMcp("POST", "/mcp", body, auth = token, sessionId = sessionId)
        assertEquals(r.text(), 200, r.status)
        return JSONObject(r.text()).getJSONObject("result")
    }

    private fun rawMcp(
        method: String,
        path: String,
        body: String,
        auth: String?, // nosemgrep
        sessionId: String? = null,
        host: String = "127.0.0.1:${mcpServer.localPort}",
        extraHeaders: Map<String, String> = emptyMap(),
    ): RawHttpResult {
        val payload = body.toByteArray(Charsets.UTF_8)
        Socket(InetAddress.getLoopbackAddress(), mcpServer.localPort).use { sock -> // nosemgrep
            sock.soTimeout = 5_000
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\n")
            sb.append("Host: $host\r\n")
            if (auth != null) sb.append("Authorization: Bearer $auth\r\n") // nosemgrep
            if (sessionId != null) sb.append("MCP-Session-Id: $sessionId\r\n")
            if (method == "POST") {
                sb.append("Content-Type: application/json\r\n")
                sb.append("Content-Length: ${payload.size}\r\n")
            }
            for ((k, v) in extraHeaders) sb.append("$k: $v\r\n")
            sb.append("Connection: close\r\n\r\n")
            val out = sock.getOutputStream()
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            if (payload.isNotEmpty()) out.write(payload)
            out.flush()
            return readHttpResponse(sock.getInputStream())
        }
    }

    private class RawHttpResult(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun text() = String(body, Charsets.UTF_8)
    }

    private fun readHttpResponse(input: InputStream): RawHttpResult {
        val raw = input.readBytes()
        val sep = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        var idx = -1
        for (i in 0..(raw.size - 4)) {
            if (raw[i] == sep[0] && raw[i + 1] == sep[1] && raw[i + 2] == sep[2] && raw[i + 3] == sep[3]) {
                idx = i
                break
            }
        }
        assertTrue("valid HTTP response", idx >= 0)
        val headerLines = String(raw, 0, idx, Charsets.ISO_8859_1).split("\r\n")
        val status = headerLines[0].split(' ')[1].toInt()
        val headers = LinkedHashMap<String, String>()
        for (line in headerLines.drop(1)) {
            val c = line.indexOf(':')
            if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
        }
        return RawHttpResult(status, headers, raw.copyOfRange(idx + 4, raw.size))
    }
}

/**
 * Faithful loopback HTTP stub of Glassworks Core's `/manage/api/` endpoints for [McpServerTest] and [McpShardTest].
 */
internal class FakeManageLoopback {
    data class ClientRecord(val id: String, val name: String, val service: String, val scopes: Set<String>)
    data class RecordedRequest(val method: String, val path: String, val headers: Map<String, String>)

    private val tokens = ConcurrentHashMap<String, ClientRecord>()
    private val revoked = Collections.synchronizedSet(HashSet<String>())
    private val expired = Collections.synchronizedSet(HashSet<String>())
    private val idempotency = ConcurrentHashMap<String, String>()
    private val applyCounts = ConcurrentHashMap<String, Int>()
    val requests: MutableList<RecordedRequest> = Collections.synchronizedList(ArrayList())
    val ranActions: MutableList<String> = Collections.synchronizedList(ArrayList())

    @Volatile var hasScreen = true
    @Volatile var hasShardsApi = true
    @Volatile var canReboot = true
    @Volatile var canInstallUpdate = true
    @Volatile var canInstallFrame = true
    @Volatile var idleSeconds = 120
    @Volatile var radioOn = true
    @Volatile var delayNextMs = 0L
    @Volatile var nextSelfStatus = 0

    /** Null as from an older Core, which doesn't say. */
    @Volatile var model: String? = "Panel Hub S1 Plus (Glassworks)"

    private var http: McpHttpServer? = null
    val port: Int get() = http?.localPort ?: -1

    fun enroll(name: String, service: String, scopes: Set<String>): String {
        val id = "c${tokens.size + 1}"
        val token = ManageApiClient.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "")
        tokens[token] = ClientRecord(id, name, service, scopes)
        return token
    }

    /** A new token of [token]'s client, whose old one runs out. */
    fun renew(token: String): String {
        val next = ManageApiClient.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "")
        tokens[next] = tokens.getValue(token)
        expired += token
        return next
    }

    fun revoke(token: String) {
        tokens.remove(token)
        revoked += token
    }

    fun applyCountFor(value: String): Int = applyCounts[value] ?: 0

    fun start() {
        val s = McpHttpServer(port = 0, handler = ::handle, bindAddress = InetAddress.getLoopbackAddress())
        s.start()
        http = s
    }

    fun stop() {
        http?.stop()
        http = null
    }

    private fun handle(req: McpHttpRequest): McpHttpResponse {
        val delay = delayNextMs
        if (delay > 0) {
            delayNextMs = 0
            Thread.sleep(delay)
        }
        requests += RecordedRequest(req.method, req.path, req.headers)

        val authHeader = req.headers["authorization"].orEmpty()
        val token = authHeader.removePrefix("Bearer ").takeIf { authHeader.startsWith("Bearer ") }.orEmpty()
        if (token in revoked) {
            return McpHttpResponse.json(401, JSONObject().put("code", "token_revoked").toString())
        }
        if (token in expired) return McpHttpResponse.json(401, JSONObject().put("code", "token_expired").toString())
        val rec = tokens[token] ?: return McpHttpResponse.json(401, JSONObject().put("code", "token_refused").toString())
        val requiredService = req.headers["x-glassworks-service"] ?: "manage-api"
        if (rec.service != requiredService) {
            return McpHttpResponse.json(403, JSONObject().put("code", "service_mismatch").toString())
        }

        val pathOnly = req.path
        val query = parseQuery(req.query)
        return when (pathOnly) {
            "/manage/api/clients/self" -> {
                val forced = nextSelfStatus
                if (forced != 0) {
                    nextSelfStatus = 0
                    McpHttpResponse.json(forced, JSONObject().put("code", "busy").toString())
                } else {
                    McpHttpResponse.json(
                        200,
                        JSONObject()
                            .put(
                                "auth",
                                JSONObject()
                                    .put("kind", "client")
                                    .put("client_id", rec.id)
                                    .put("client_name", rec.name)
                                    .put("service", rec.service)
                                    .put("scopes", JSONArray(rec.scopes.sorted())),
                            )
                            .put("operations", operationsArray(rec))
                            .put("model", model)
                            .toString(),
                    )
                }
            }
            "/manage/api/capabilities" -> {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                McpHttpResponse.json(200, capabilitiesJson(rec).toString())
            }
            "/manage/api/health" -> {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                McpHttpResponse.json(200, JSONObject().put("api", 1).put("frame", "S1 Plus").put("version", "1.2.0").toString())
            }
            "/manage/api/diagnostics" -> {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                McpHttpResponse.json(200, diagnosticsJson(query["shard"]).toString())
            }
            "/manage/api/logs" -> {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                McpHttpResponse.json(
                    200,
                    JSONObject()
                        .put("entries", JSONArray().put(JSONObject().put("level", "info").put("source", "App").put("text", "token <token> scrubbed")))
                        .put("truncated", false)
                        .toString(),
                )
            }
            "/manage/api/settings" -> if (req.method == "GET") {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                McpHttpResponse.json(200, settingsJson().toString())
            } else {
                if ("settings" !in rec.scopes) return insufficient("settings")
                handleSettingsPost(req, rec)
            }
            "/manage/api/settings/preview" -> {
                if ("diagnostics" !in rec.scopes) return insufficient("diagnostics")
                val body = JSONObject(String(req.body, Charsets.UTF_8))
                val value = body.getString("value")
                McpHttpResponse.json(
                    200,
                    JSONObject()
                        .put("status", "ready")
                        .put("valid", true)
                        .put("allowed", true)
                        .put("changed", value != idleSeconds.toString())
                        .put("current", JSONObject().put("value", idleSeconds.toString()))
                        .put("proposed", JSONObject().put("value", value))
                        .toString(),
                )
            }
            "/manage/api/action" -> {
                val body = JSONObject(String(req.body, Charsets.UTF_8))
                val action = body.getString("action")
                if (action == "open-setup" || action == "close-setup") {
                    return McpHttpResponse.json(403, JSONObject().put("code", "ha_admin_required").toString())
                }
                val needed = if (action == "update" || action == "install" || action == "install-frame") "software" else "actions"
                if (needed !in rec.scopes) return insufficient(needed)
                ranActions += action
                McpHttpResponse.json(200, JSONObject().put("ok", true).put("action", action).toString())
            }
            "/manage/api/identify" -> {
                if ("actions" !in rec.scopes) return insufficient("actions")
                McpHttpResponse.json(200, JSONObject().put("ok", true).toString())
            }
            "/manage/api/shards" -> {
                if ("software" !in rec.scopes) return insufficient("software")
                McpHttpResponse.json(200, JSONObject().put("ok", true).put("status", "applied").toString())
            }
            "/manage/api/screen" -> {
                if ("screen" !in rec.scopes) return insufficient("screen")
                McpHttpResponse(
                    200,
                    mapOf("Content-Type" to "image/jpeg", "X-Glassworks-Asleep" to "0"),
                    SAMPLE_JPEG,
                )
            }
            else -> McpHttpResponse.json(404, JSONObject().put("code", "not_found").toString())
        }
    }

    private fun handleSettingsPost(req: McpHttpRequest, rec: ClientRecord): McpHttpResponse {
        val body = JSONObject(String(req.body, Charsets.UTF_8))
        val section = body.optString("section")
        val key = body.optString("key")
        val value = body.optString("value")

        if (section == "relay") {
            return McpHttpResponse.json(
                422,
                JSONObject()
                    .put("code", "per_panel_protected")
                    .put("panel_step_required", true)
                    .toString(),
            )
        }
        val idem = req.headers["idempotency-key"]
        if (idem != null) {
            idempotency["${rec.id}:$idem"]?.let { prev ->
                return McpHttpResponse.json(200, JSONObject(prev).put("replayed", true).toString())
            }
        }
        if (section == "radio" && key == "on" && value == "off") {
            if (body.optString("answer") != "confirm-radio-off") {
                return McpHttpResponse.json(
                    409,
                    JSONObject()
                        .put("code", "confirmation_required")
                        .put("status", "approval_required")
                        .put("ask", JSONObject().put("id", "confirm-radio-off").put("title", "Turn radio off?"))
                        .toString(),
                )
            }
            radioOn = false
            val ok = JSONObject().put("ok", true).put("status", "applied").put("value", "off").toString()
            if (idem != null) idempotency["${rec.id}:$idem"] = ok
            return McpHttpResponse.json(200, ok)
        }
        idleSeconds = value.toIntOrNull() ?: idleSeconds
        applyCounts.merge(value, 1, Int::plus)
        val ok = JSONObject().put("ok", true).put("status", "applied").put("changed", true).put("value", value).toString()
        if (idem != null) idempotency["${rec.id}:$idem"] = ok
        return McpHttpResponse.json(200, ok)
    }

    private fun capabilitiesJson(rec: ClientRecord): JSONObject = JSONObject()
        .put("api", 1)
        .put("schema_version", 2)
        .put("operations", operationsArray(rec))

    private fun operationsArray(rec: ClientRecord): JSONArray {
        val ops = JSONArray()
        fun add(id: String, scope: String, available: Boolean = true) {
            ops.put(
                JSONObject()
                    .put("id", id)
                    .put("available_via_api", available)
                    .put("permitted", available && scope in rec.scopes)
                    .put("scope", scope),
            )
        }
        add("capabilities", "diagnostics")
        add("health", "diagnostics")
        add("diagnostics", "diagnostics")
        add("logs", "diagnostics")
        add("settings_read", "diagnostics")
        add("settings_preview", "diagnostics")
        add("settings_write", "settings")
        add("action_reload", "actions")
        add("action_restart", "actions")
        add("action_reboot", "actions", available = canReboot)
        add("action_check_updates", "software")
        add("action_install_update", "software", available = canInstallUpdate)
        add("action_install_frame", "software", available = canInstallFrame)
        ops.put(
            JSONObject()
                .put("id", "action_open_setup")
                .put("available_via_api", true)
                .put("ha_admin_only", true)
                .put("permitted", false)
                .put("reason_code", "ha_admin_required"),
        )
        ops.put(
            JSONObject()
                .put("id", "action_close_setup")
                .put("available_via_api", true)
                .put("ha_admin_only", true)
                .put("permitted", false)
                .put("reason_code", "ha_admin_required"),
        )
        add("action_identify", "actions", available = hasScreen)
        add("shards_official_install", "software", available = hasShardsApi)
        add("screen_capture", "screen", available = hasScreen)
        return ops
    }

    private fun diagnosticsJson(shardFilter: String?): JSONObject {
        val intercom = JSONObject()
            .put("id", "intercom")
            .put("version", "1.1.0")
            .put("running", true)
            .put(
                "diagnostics",
                JSONObject()
                    .put("schema_version", 1)
                    .put("state", "problem")
                    .put("summary", "video_packets_dropped")
                    .put(
                        "fields",
                        JSONObject()
                            .put("sip_registration", "registered")
                            .put("call_state", "idle")
                            .put("call_scope", "last")
                            .put("audio_established", "true")
                            .put("video_offered", "true")
                            .put("video_packets_received", "42")
                            .put("video_packets_dropped", "42")
                            .put("video_surface_attached", "true")
                            .put("video_first_frame_displayed", "false")
                            .put("video_diagnosis", "packets_dropped"),
                    ),
            )
        val shards = JSONArray()
        if (shardFilter == null || shardFilter == "intercom") shards.put(intercom)
        return JSONObject().put("api", 1).put("schema_version", 2).put("shards", shards)
    }

    private fun settingsJson(): JSONObject = JSONObject().put(
        "sections",
        JSONArray().put(
            JSONObject().put("id", "screen").put(
                "items",
                JSONArray().put(
                    JSONObject().put("key", "Turn off when idle").put("value", idleSeconds.toString()).put("writable", true),
                ),
            ),
        ),
    )

    private fun insufficient(scope: String) =
        McpHttpResponse.json(403, JSONObject().put("code", "insufficient_scope").put("required_scope", scope).toString())

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isEmpty()) return emptyMap()
        return q.split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null
            else URLDecoder.decode(part.substring(0, eq), "UTF-8") to URLDecoder.decode(part.substring(eq + 1), "UTF-8")
        }.toMap()
    }

    companion object {
        val SAMPLE_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
    }
}
