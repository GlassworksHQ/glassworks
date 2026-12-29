/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * MCP Streamable HTTP JSON-RPC 2.0 protocol handler (`POST /mcp` and `DELETE /mcp`).
 *
 * - Stateless request/response (`application/json` on `POST /mcp`, `405` on `GET /mcp`): no long-lived SSE sockets.
 * - Strict `Host` and `Origin` validation to block DNS rebinding and cross-origin browser attacks.
 * - Requires `Authorization: Bearer gwc_...` bound to `service: "mcp"` verified by Core on every request; never
 *   accepts or forwards Home Assistant admin tokens.
 * - Tracks bounded `MCP-Session-Id` sessions bound to the SHA-256 hash of the caller's token (never raw tokens).
 *   Revocation, expiry, or [clearSessions] immediately invalidates access.
 */
internal class McpProtocol(
    private val bridge: ManageBridge,
    private val ownHosts: () -> Set<String>,
    private val tools: McpTools = McpTools(),
    private val managePort: Int = ManageApiClient.DEFAULT_MANAGE_PORT,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val onSessionsChanged: (Int) -> Unit = {},
) {
    private data class Session(
        val id: String,
        val clientId: String,
        /** The token last seen with it: a client that signed in renews its token and keeps its session. */
        @Volatile var tokenHash: ByteArray,
        val protocolVersion: String,
        val createdMs: Long,
        @Volatile var lastUsedMs: Long,
    )

    private val sessions = ConcurrentHashMap<String, Session>()
    private val requestsCounter = AtomicLong()
    private val authFailureCounter = AtomicLong()

    val activeSessionCount: Int
        get() {
            pruneExpired()
            return sessions.size
        }

    val requestsTotal: Long get() = requestsCounter.get()
    val authFailures: Long get() = authFailureCounter.get()

    /** Drops every active session immediately (called on shard stop, port change, or Disconnect all). */
    fun clearSessions() {
        val had = synchronized(sessions) {
            val nonEmpty = sessions.isNotEmpty()
            sessions.clear()
            nonEmpty
        }
        if (had) onSessionsChanged(0)
    }

    fun handle(req: McpHttpRequest): McpHttpResponse {
        val hosts = ownHosts()
        if (!McpHttpServer.hostAllowed(req.headers["host"], hosts)) {
            return McpHttpResponse.json(403, """{"code":"host_not_allowed"}""")
        }
        if (!McpHttpServer.originAllowed(req.headers["origin"], hosts)) {
            return McpHttpResponse.json(403, """{"code":"origin_not_allowed"}""")
        }
        if (req.path == RESOURCE_METADATA || req.path == RESOURCE_METADATA + MCP_PATH) return resourceMetadata(req)
        if (req.path != MCP_PATH) {
            return McpHttpResponse.json(404, """{"code":"not_found"}""")
        }
        return when (req.method) {
            "OPTIONS" -> McpHttpResponse.empty(204, corsHeaders(req))
            "GET" -> McpHttpResponse.json(
                405,
                """{"code":"method_not_allowed"}""",
                mapOf("allow" to ALLOWED_METHODS) + corsHeaders(req),
            )
            "DELETE" -> handleDelete(req)
            "POST" -> handlePost(req)
            else -> McpHttpResponse.json(
                405,
                """{"code":"method_not_allowed"}""",
                mapOf("allow" to ALLOWED_METHODS) + corsHeaders(req),
            )
        }
    }

    /** RFC 9728: whose sign-in lets a client in here. It's Core's, on the Manage port of the address the client used. */
    private fun resourceMetadata(req: McpHttpRequest): McpHttpResponse {
        val cors = corsHeaders(req, METADATA_METHODS)
        if (req.method == "OPTIONS") return McpHttpResponse.empty(204, cors)
        if (req.method != "GET") return McpHttpResponse.json(405, """{"code":"method_not_allowed"}""", mapOf("allow" to METADATA_METHODS) + cors)
        val host = req.headers["host"].orEmpty().trim().lowercase()
        val body = JSONObject()
            .put("resource", "http://$host$MCP_PATH")
            .put("authorization_servers", JSONArray(listOf("http://" + host.withoutPort() + ":" + managePort)))
            .put("scopes_supported", JSONArray(SCOPES))
            .put("bearer_methods_supported", JSONArray(listOf("header")))
        return McpHttpResponse.json(200, body.toString(), cors)
    }

    private fun String.withoutPort() = if (startsWith("[")) substringBefore(']') + "]" else substringBefore(':')

    /**
     * What a 401 carries: where a client finds the sign-in. It names no scope: a client would then ask for that one only,
     * and the administrator couldn't allow more. Without one it asks for all of [SCOPES], and they pick.
     */
    private fun challenge(req: McpHttpRequest): Map<String, String> = mapOf(
        "WWW-Authenticate" to ManageApiClient.BEARER_SCHEME + " resource_metadata=\"http://" +
            req.headers["host"].orEmpty().trim().lowercase() + RESOURCE_METADATA + MCP_PATH + '"',
    )

    private fun handleDelete(req: McpHttpRequest): McpHttpResponse {
        requestsCounter.incrementAndGet()
        val token = extractClientToken(req) ?: return unauthorized(req, "unauthorized")
        val sessionId = req.headers[SESSION_HEADER]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return McpHttpResponse.json(400, """{"code":"missing_session"}""", corsHeaders(req))
        val session = lookupSession(sessionId)
            ?: return McpHttpResponse.json(404, """{"code":"session_not_found"}""", corsHeaders(req))
        if (!tokenMatches(token, session) && !renewed(token, session)) return sessionErrorResponse(req, token)
        when (val auth = verifyWithCore(token)) {
            is CoreAuth.Ok -> {
                removeSession(sessionId)
                return McpHttpResponse.empty(204, corsHeaders(req))
            }
            is CoreAuth.Denied -> {
                removeSession(sessionId)
                return authDeniedResponse(req, auth)
            }
            CoreAuth.Timeout -> return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            is CoreAuth.Unreachable -> return McpHttpResponse.json(503, """{"code":"${auth.code}"}""", corsHeaders(req))
        }
    }

    private fun handlePost(req: McpHttpRequest): McpHttpResponse {
        requestsCounter.incrementAndGet()
        val token = extractClientToken(req) ?: return unauthorized(req, "unauthorized")
        val protoHeader = req.headers[PROTOCOL_HEADER]?.trim()?.takeIf { it.isNotEmpty() }
        if (protoHeader != null && protoHeader !in SUPPORTED_PROTOCOL_VERSIONS) {
            return McpHttpResponse.json(400, """{"code":"unsupported_protocol_version"}""", corsHeaders(req))
        }
        val ct = req.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
        if (ct != "application/json") {
            return McpHttpResponse.json(415, """{"code":"unsupported_media_type"}""", corsHeaders(req))
        }

        val bodyText = String(req.body, Charsets.UTF_8).trim()
        if (bodyText.startsWith("[")) {
            return handleBatchPost(req, bodyText, token)
        }
        val rpc = runCatching { JSONObject(bodyText) }.getOrNull()
            ?: return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32700, "parse_error")
        return handleSingleRpc(req, rpc, token)
    }

    private fun handleBatchPost(req: McpHttpRequest, bodyText: String, token: String): McpHttpResponse {
        val batch = runCatching { JSONArray(bodyText) }.getOrNull()
            ?: return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32700, "parse_error")
        if (batch.length() == 0 || batch.length() > MAX_BATCH_SIZE) {
            return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32600, "invalid_request")
        }
        val responses = JSONArray()
        var lastHeaders: Map<String, String> = emptyMap()
        for (i in 0 until batch.length()) {
            val item = batch.optJSONObject(i)
            if (item == null) {
                responses.put(jsonRpcErrorObject(JSONObject.NULL, -32600, "invalid_request"))
                continue
            }
            val single = handleSingleRpc(req, item, token)
            if (single.status == 401 || single.status == 403 || single.status == 404 || single.status == 503) {
                return single
            }
            if (single.status == 202) continue
            val parsed = runCatching { JSONObject(String(single.body, Charsets.UTF_8)) }.getOrNull()
            // Non-JSON-RPC transport errors (such as 400 missing_session) must not be embedded in a 200 batch array.
            if (parsed == null || parsed.optString("jsonrpc") != "2.0") {
                return single
            }
            lastHeaders = single.headers
            responses.put(parsed)
        }
        if (responses.length() == 0) {
            return McpHttpResponse.empty(202, corsHeaders(req))
        }
        val extra = buildMap {
            lastHeaders[SESSION_HEADER_WIRE]?.let { put(SESSION_HEADER_WIRE, it) }
            lastHeaders[PROTOCOL_HEADER_WIRE]?.let { put(PROTOCOL_HEADER_WIRE, it) }
        } + corsHeaders(req)
        return McpHttpResponse.json(200, responses.toString(), extra)
    }

    private fun handleSingleRpc(req: McpHttpRequest, rpc: JSONObject, token: String): McpHttpResponse {
        if (rpc.optString("jsonrpc") != "2.0") {
            return jsonRpcErrorResponse(req, 400, rpc.opt("id") ?: JSONObject.NULL, -32600, "invalid_request")
        }
        val hasMethod = rpc.has("method") && !rpc.isNull("method")
        if (!hasMethod) {
            // Client-sent JSON-RPC response (result/error without method): validate session and acknowledge with 202.
            if (rpc.has("result") || rpc.has("error")) {
                val session = requireSession(req, token) ?: return sessionErrorResponse(req, token)
                return handleNotification(req, session, token)
            }
            return jsonRpcErrorResponse(req, 400, rpc.opt("id") ?: JSONObject.NULL, -32600, "invalid_request")
        }
        val method = rpc.optString("method").takeIf { it.isNotEmpty() }
            ?: return jsonRpcErrorResponse(req, 400, rpc.opt("id") ?: JSONObject.NULL, -32600, "invalid_request")
        val hasId = rpc.has("id")
        val id = if (hasId) rpc.opt("id") ?: JSONObject.NULL else null
        val rawParams = if (rpc.has("params") && !rpc.isNull("params")) rpc.opt("params") else null
        if (rawParams != null && rawParams !is JSONObject) {
            return jsonRpcErrorResponse(req, 200, id ?: JSONObject.NULL, -32602, "invalid_params")
        }
        val params = (rawParams as? JSONObject) ?: JSONObject()

        if (method == "initialize") {
            return handleInitialize(req, id, params, token)
        }

        val session = requireSession(req, token) ?: return sessionErrorResponse(req, token)
        if (!hasId) {
            return handleNotification(req, session, token)
        }

        return when (method) {
            "ping" -> handlePing(req, id!!, session, token)
            "tools/list" -> handleToolsList(req, id!!, session, token)
            "tools/call" -> handleToolsCall(req, id!!, params, session, token)
            else -> when (val auth = verifyWithCore(token)) {
                is CoreAuth.Ok -> jsonRpcErrorResponse(req, 200, id!!, -32601, "method_not_found", sessionHeaders(session))
                is CoreAuth.Denied -> {
                    endUnlessExpired(session, auth.code)
                    authDeniedResponse(req, auth)
                }
                CoreAuth.Timeout -> McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
                is CoreAuth.Unreachable -> McpHttpResponse.json(503, """{"code":"${auth.code}"}""", corsHeaders(req))
            }
        }
    }

    private fun requireSession(req: McpHttpRequest, token: String): Session? {
        val sessionId = req.headers[SESSION_HEADER]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val session = lookupSession(sessionId) ?: return null
        return if (tokenMatches(token, session) || renewed(token, session)) session else null
    }

    /** Whether [token] is a newer one of the client that opened [session], as Core says. */
    private fun renewed(token: String, session: Session): Boolean {
        val auth = verifyWithCore(token) as? CoreAuth.Ok ?: return false
        if (auth.clientId != session.clientId) return false
        session.tokenHash = sha256(token)
        return true
    }

    /** [session] ends with its client's access, but not when only the token ran out: the client renews that and goes on. */
    private fun endUnlessExpired(session: Session, code: String?) {
        if (code != TOKEN_EXPIRED) removeSession(session.id)
    }

    private fun sessionErrorResponse(req: McpHttpRequest, token: String): McpHttpResponse {
        val sessionId = req.headers[SESSION_HEADER]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return McpHttpResponse.json(400, """{"code":"missing_session"}""", corsHeaders(req))
        val session = lookupSession(sessionId)
            ?: return McpHttpResponse.json(404, """{"code":"session_not_found"}""", corsHeaders(req))
        if (!tokenMatches(token, session)) {
            when (val auth = verifyWithCore(token)) {
                is CoreAuth.Denied -> {
                    authFailureCounter.incrementAndGet()
                    return authDeniedResponse(req, auth)
                }
                // No answer says nothing about the token: the client tries again and keeps its session.
                CoreAuth.Timeout -> return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
                is CoreAuth.Unreachable -> return unavailableResponse(req, auth.code)
                // Its own client after all: Core didn't answer the first time.
                is CoreAuth.Ok -> if (auth.clientId == session.clientId) return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            }
            authFailureCounter.incrementAndGet()
            return McpHttpResponse.json(403, """{"code":"session_mismatch"}""", corsHeaders(req))
        }
        return McpHttpResponse.json(404, """{"code":"session_not_found"}""", corsHeaders(req))
    }

    private fun handleInitialize(
        req: McpHttpRequest,
        id: Any?,
        params: JSONObject,
        token: String,
    ): McpHttpResponse {
        if (id == null) return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32600, "invalid_request")
        val auth = when (val r = verifyWithCore(token)) {
            is CoreAuth.Ok -> r
            is CoreAuth.Denied -> return authDeniedResponse(req, r)
            CoreAuth.Timeout -> return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            is CoreAuth.Unreachable -> return unavailableResponse(req, r.code)
        }
        val requested = params.optString("protocolVersion").trim()
        val negotiated = if (requested in SUPPORTED_PROTOCOL_VERSIONS) requested else DEFAULT_PROTOCOL_VERSION
        val session = createSession(auth.clientId, token, negotiated)

        val result = JSONObject()
            .put("protocolVersion", negotiated)
            .put(
                "capabilities",
                JSONObject().put("tools", JSONObject().put("listChanged", false)),
            )
            .put(
                "serverInfo",
                JSONObject()
                    .put("name", SERVER_NAME)
                    .put("version", SERVER_VERSION),
            )
        return jsonRpcResultResponse(req, id, result, sessionHeaders(session))
    }

    private fun handleNotification(req: McpHttpRequest, session: Session, token: String): McpHttpResponse {
        return when (val auth = verifyWithCore(token)) {
            is CoreAuth.Ok -> {
                touchSession(session)
                McpHttpResponse.empty(202, sessionHeaders(session) + corsHeaders(req))
            }
            is CoreAuth.Denied -> {
                endUnlessExpired(session, auth.code)
                authDeniedResponse(req, auth)
            }
            CoreAuth.Timeout -> McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            is CoreAuth.Unreachable -> unavailableResponse(req, auth.code)
        }
    }

    private fun handlePing(req: McpHttpRequest, id: Any?, session: Session, token: String): McpHttpResponse {
        if (id == null) return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32600, "invalid_request")
        return when (val auth = verifyWithCore(token)) {
            is CoreAuth.Ok -> {
                touchSession(session)
                jsonRpcResultResponse(req, id, JSONObject(), sessionHeaders(session))
            }
            is CoreAuth.Denied -> {
                endUnlessExpired(session, auth.code)
                authDeniedResponse(req, auth)
            }
            CoreAuth.Timeout -> McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            is CoreAuth.Unreachable -> unavailableResponse(req, auth.code)
        }
    }

    private fun handleToolsList(req: McpHttpRequest, id: Any?, session: Session, token: String): McpHttpResponse {
        if (id == null) return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32600, "invalid_request")
        val toolsArray: JSONArray = when (val caps = bridge.get("/manage/api/capabilities", emptyMap(), token)) {
            ManageCallResult.Timeout -> return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
            is ManageCallResult.Unreachable -> return unavailableResponse(req, caps.code)
            is ManageCallResult.Ok -> {
                val res = caps.response
                val body = parseJson(res.text())
                when {
                    res.status == 200 && body != null -> {
                        touchSession(session)
                        tools.listFromCapabilities(body)
                    }
                    res.status == 401 -> {
                        endUnlessExpired(session, body?.optString("code"))
                        authFailureCounter.incrementAndGet()
                        return unauthorized(req, body?.optString("code", "unauthorized") ?: "unauthorized")
                    }
                    res.status == 403 && body?.optString("code") == "service_mismatch" -> {
                        removeSession(session.id)
                        authFailureCounter.incrementAndGet()
                        return McpHttpResponse.json(403, body.toString(), corsHeaders(req))
                    }
                    res.status == 403 && body?.optString("code") == "insufficient_scope" -> {
                        // Client lacks `diagnostics` scope: read Core's operations matrix (and scopes) from /clients/self.
                        when (val self = verifyWithCore(token)) {
                            is CoreAuth.Ok -> {
                                touchSession(session)
                                if (self.operations != null) {
                                    tools.listFromOperations(self.operations)
                                } else {
                                    tools.listFromScopes(self.scopes)
                                }
                            }
                            is CoreAuth.Denied -> {
                                endUnlessExpired(session, self.code)
                                return authDeniedResponse(req, self)
                            }
                            CoreAuth.Timeout -> return McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
                            is CoreAuth.Unreachable -> return unavailableResponse(req, self.code)
                        }
                    }
                    else -> return McpHttpResponse.json(503, """{"code":"upstream_error"}""", corsHeaders(req))
                }
            }
        }
        return jsonRpcResultResponse(req, id, JSONObject().put("tools", toolsArray), sessionHeaders(session))
    }

    private fun handleToolsCall(
        req: McpHttpRequest,
        id: Any?,
        params: JSONObject,
        session: Session,
        token: String,
    ): McpHttpResponse {
        if (id == null) return jsonRpcErrorResponse(req, 400, JSONObject.NULL, -32600, "invalid_request")
        val toolName = params.optString("name").trim()
        if (toolName.isEmpty()) {
            return invalidParamsAfterCoreAuth(req, id, session, token, "missing_tool_name")
        }
        val rawArgs = if (params.has("arguments") && !params.isNull("arguments")) params.opt("arguments") else null
        if (rawArgs != null && rawArgs !is JSONObject) {
            return invalidParamsAfterCoreAuth(req, id, session, token, "invalid_arguments")
        }
        val args = (rawArgs as? JSONObject) ?: JSONObject()
        return when (val outcome = tools.call(toolName, args, token, bridge)) {
            is McpTools.CallOutcome.Ok -> {
                touchSession(session)
                jsonRpcResultResponse(req, id, outcome.result, sessionHeaders(session))
            }
            is McpTools.CallOutcome.ToolError -> {
                touchSession(session)
                jsonRpcResultResponse(req, id, outcome.result, sessionHeaders(session))
            }
            is McpTools.CallOutcome.InvalidParams ->
                invalidParamsAfterCoreAuth(req, id, session, token, outcome.code)
            is McpTools.CallOutcome.AuthFailed -> {
                endUnlessExpired(session, outcome.body.optString("code"))
                authFailureCounter.incrementAndGet()
                val extra = if (outcome.status == 401) challenge(req) else emptyMap()
                McpHttpResponse.json(outcome.status, outcome.body.toString(), extra + corsHeaders(req))
            }
        }
    }

    private fun invalidParamsAfterCoreAuth(
        req: McpHttpRequest,
        id: Any,
        session: Session,
        token: String,
        code: String,
    ): McpHttpResponse = when (val auth = verifyWithCore(token)) {
        is CoreAuth.Ok -> {
            touchSession(session)
            jsonRpcErrorResponse(req, 200, id, -32602, code, sessionHeaders(session))
        }
        is CoreAuth.Denied -> {
            endUnlessExpired(session, auth.code)
            authDeniedResponse(req, auth)
        }
        CoreAuth.Timeout -> McpHttpResponse.json(503, """{"code":"upstream_timeout"}""", corsHeaders(req))
        is CoreAuth.Unreachable -> unavailableResponse(req, auth.code)
    }

    private fun unavailableResponse(req: McpHttpRequest, code: String): McpHttpResponse =
        McpHttpResponse.json(503, JSONObject().put("code", code).toString(), corsHeaders(req))

    // ------------------------------------------------------------------ Core auth & sessions

    private sealed class CoreAuth {
        class Ok(val clientId: String, val scopes: Set<String>, val operations: JSONArray? = null) : CoreAuth()
        class Denied(val status: Int, val code: String, val body: JSONObject) : CoreAuth()
        data object Timeout : CoreAuth()
        class Unreachable(val code: String) : CoreAuth()
    }

    private fun verifyWithCore(token: String): CoreAuth {
        return when (val call = bridge.get("/manage/api/clients/self", emptyMap(), token)) {
            ManageCallResult.Timeout -> CoreAuth.Timeout
            is ManageCallResult.Unreachable -> CoreAuth.Unreachable(call.code)
            is ManageCallResult.Ok -> {
                val res = call.response
                val body = parseJson(res.text())
                if (res.status == 200 && body != null) {
                    val auth = body.optJSONObject("auth")
                    val kind = auth?.optString("kind")
                    val service = auth?.optString("service")
                    val clientId = auth?.optString("client_id").orEmpty()
                    if (kind != "client" || service != ManageApiClient.MCP_SERVICE || clientId.isEmpty()) {
                        authFailureCounter.incrementAndGet()
                        return CoreAuth.Denied(403, "service_mismatch", JSONObject().put("code", "service_mismatch"))
                    }
                    val scopesArr = auth?.optJSONArray("scopes") ?: JSONArray()
                    val scopes = LinkedHashSet<String>()
                    for (i in 0 until scopesArr.length()) {
                        val s = scopesArr.optString(i)
                        if (s.isNotEmpty()) scopes += s
                    }
                    CoreAuth.Ok(clientId, scopes, body.optJSONArray("operations"))
                } else if (res.status == 401 || res.status == 403) {
                    authFailureCounter.incrementAndGet()
                    val code = body?.optString("code").orEmpty().ifEmpty { if (res.status == 403) "forbidden" else "unauthorized" }
                    CoreAuth.Denied(res.status, code, body ?: JSONObject().put("code", code))
                } else {
                    // Upstream 5xx / non-auth error (e.g. Core HTTP pool busy): keep active sessions and report 503.
                    val code = body?.optString("code").orEmpty().ifEmpty { "upstream_error" }
                    CoreAuth.Unreachable(code)
                }
            }
        }
    }

    private fun extractClientToken(req: McpHttpRequest): String? {
        val header = req.headers["authorization"]?.trim() ?: return null
        val prefix = "${ManageApiClient.BEARER_SCHEME} "
        if (header.length <= prefix.length || !header.regionMatches(0, prefix, 0, prefix.length, ignoreCase = true)) {
            authFailureCounter.incrementAndGet()
            return null
        }
        val token = header.substring(prefix.length).trim()
        if (!ManageApiClient.isClientToken(token)) {
            authFailureCounter.incrementAndGet()
            return null
        }
        return token
    }

    private fun createSession(clientId: String, token: String, protocolVersion: String): Session {
        val (session, count) = synchronized(sessions) {
            pruneExpiredLocked()
            val ownSessions = sessions.values.filter { it.clientId == clientId }
            if (ownSessions.size >= MAX_SESSIONS_PER_CLIENT) {
                ownSessions.minByOrNull { it.lastUsedMs }?.let { sessions.remove(it.id) }
            }
            while (sessions.size >= MAX_SESSIONS) {
                val oldest = sessions.values.minByOrNull { it.lastUsedMs } ?: break
                sessions.remove(oldest.id)
            }
            val now = clock()
            val id = randomId()
            val s = Session(
                id = id,
                clientId = clientId,
                tokenHash = sha256(token),
                protocolVersion = protocolVersion,
                createdMs = now,
                lastUsedMs = now,
            )
            sessions[id] = s
            s to sessions.size
        }
        onSessionsChanged(count)
        return session
    }

    private fun lookupSession(id: String): Session? {
        val (found, prunedCount) = synchronized(sessions) {
            val pruned = pruneExpiredLocked()
            sessions[id] to if (pruned) sessions.size else -1
        }
        if (prunedCount >= 0) onSessionsChanged(prunedCount)
        return found
    }

    private fun touchSession(session: Session) {
        session.lastUsedMs = clock()
    }

    private fun removeSession(id: String) {
        val count = synchronized(sessions) {
            if (sessions.remove(id) != null) sessions.size else -1
        }
        if (count >= 0) onSessionsChanged(count)
    }

    private fun pruneExpired() {
        val count = synchronized(sessions) {
            if (pruneExpiredLocked()) sessions.size else -1
        }
        if (count >= 0) onSessionsChanged(count)
    }

    private fun pruneExpiredLocked(): Boolean {
        val cutoff = clock() - SESSION_IDLE_TTL_MS
        var removed = false
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.lastUsedMs < cutoff) {
                it.remove()
                removed = true
            }
        }
        return removed
    }

    private fun tokenMatches(token: String, session: Session): Boolean =
        MessageDigest.isEqual(sha256(token), session.tokenHash)

    private fun sha256(raw: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))

    private fun randomId(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    // ------------------------------------------------------------------ HTTP & JSON-RPC responses

    private fun sessionHeaders(session: Session): Map<String, String> = mapOf(
        SESSION_HEADER_WIRE to session.id,
        PROTOCOL_HEADER_WIRE to session.protocolVersion,
    )

    private fun corsHeaders(req: McpHttpRequest, methods: String = ALLOWED_METHODS): Map<String, String> {
        val origin = req.headers["origin"] ?: return emptyMap()
        return mapOf(
            "Access-Control-Allow-Origin" to origin,
            "Access-Control-Allow-Methods" to methods,
            "Access-Control-Allow-Headers" to ALLOWED_HEADERS,
            "Access-Control-Expose-Headers" to EXPOSED_HEADERS,
            "Access-Control-Max-Age" to "600",
        )
    }

    private fun unauthorized(req: McpHttpRequest, code: String): McpHttpResponse =
        McpHttpResponse.json(401, JSONObject().put("code", code).toString(), challenge(req) + corsHeaders(req))

    private fun authDeniedResponse(req: McpHttpRequest, denied: CoreAuth.Denied): McpHttpResponse {
        val extra = if (denied.status == 401) challenge(req) else emptyMap()
        return McpHttpResponse.json(denied.status, denied.body.toString(), extra + corsHeaders(req))
    }

    private fun jsonRpcResultResponse(
        req: McpHttpRequest,
        id: Any,
        result: JSONObject,
        extra: Map<String, String> = emptyMap(),
    ): McpHttpResponse {
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("result", result)
        return McpHttpResponse.json(200, payload.toString(), extra + corsHeaders(req))
    }

    private fun jsonRpcErrorObject(id: Any, code: Int, message: String): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun jsonRpcErrorResponse(
        req: McpHttpRequest,
        httpStatus: Int,
        id: Any,
        code: Int,
        message: String,
        extra: Map<String, String> = emptyMap(),
    ): McpHttpResponse =
        McpHttpResponse.json(httpStatus, jsonRpcErrorObject(id, code, message).toString(), extra + corsHeaders(req))

    private fun parseJson(text: String): JSONObject? = runCatching {
        if (text.isBlank()) null else JSONObject(text)
    }.getOrNull()

    companion object {
        const val MCP_PATH = "/mcp"
        const val SERVER_NAME = "glassworks-mcp"
        const val SERVER_VERSION = "1.1.0"
        const val DEFAULT_PROTOCOL_VERSION = "2025-06-18"
        val SUPPORTED_PROTOCOL_VERSIONS = setOf("2025-06-18", "2025-03-26")
        const val SESSION_HEADER = "mcp-session-id"
        const val SESSION_HEADER_WIRE = "MCP-Session-Id"
        const val PROTOCOL_HEADER = "mcp-protocol-version"
        const val PROTOCOL_HEADER_WIRE = "MCP-Protocol-Version"
        const val MAX_SESSIONS = 16
        const val MAX_SESSIONS_PER_CLIENT = 4
        const val MAX_BATCH_SIZE = 16
        const val SESSION_IDLE_TTL_MS = 3600_000L
        private const val TOKEN_EXPIRED = "token_expired"
        const val RESOURCE_METADATA = "/.well-known/oauth-protected-resource"
        private val SCOPES = listOf("diagnostics", "settings", "actions", "software", "screen")
        private val ALLOWED_METHODS = listOf("POST", "DELETE", "OPTIONS").joinToString(",")
        private val ALLOWED_HEADERS = listOf("authorization", "Content-Type", "accept", SESSION_HEADER_WIRE, PROTOCOL_HEADER_WIRE).joinToString(",")
        private val METADATA_METHODS = listOf("GET", "OPTIONS").joinToString(",")
        private val EXPOSED_HEADERS = listOf(SESSION_HEADER_WIRE, PROTOCOL_HEADER_WIRE, "WWW-Authenticate").joinToString(",")
    }
}
