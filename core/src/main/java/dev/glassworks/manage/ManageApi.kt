/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.copyKey
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.copyKeys
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import org.json.JSONArray
import org.json.JSONObject

/**
 * The panel's Manage API (#466, #4812):
 *
 * - Preserves full v1 compatibility for All panels (`/manage/api/hello`, `/manage/api/settings`, `/manage/api/health`,
 *   `/manage/api/backup`, `/manage/api/screen`, `/manage/api/identify`, `/manage/api/action`, `/manage/api/shards`).
 * - Extends the surface for local programmatic clients with per-client scoped credentials ([ClientStore]), owner
 *   enrollment ([PendingEnrollments]), capability inspection (`/manage/api/capabilities`), non-mutating validation &
 *   preview (`/manage/api/settings/preview`), safe idempotent retries ([ApiIdempotency]), bounded redacted diagnostics
 *   and logs (`/manage/api/diagnostics`, `/manage/api/logs`), and stable machine-readable outcome/error codes.
 *
 * Authorization accepts either:
 * 1. An enrolled per-panel client token (`gwc_...`, verified locally via SHA-256 against [ClientStore] and enforced by
 *    [ManageScope], continuing to work during temporary Home Assistant outages until expired or revoked), or
 * 2. A Home Assistant administrator access token (`Authorization: Bearer ...`), verified with this panel's own local
 *    Home Assistant ([HaTokenCheck]).
 *
 * No browser cookie counts here, so cross-origin web pages cannot act on a Manage session. Every validation,
 * confirmation, local-only restriction, write-only credential guard, and redaction check reuses Core's single
 * implementation.
 */
class ManageApi(
    private val host: ManageHost,
    private val check: HaTokenCheck,
    /** The HA address the panel uses now: a request runs only for the address that confirmed its user. */
    private val haBase: () -> String?,
    /** [SettingsChange.change] on the panel's main thread: null, why not, or [pending] while it still runs. */
    private val apply: (SettingsItem, String) -> String?,
    private val pending: String,
    private val event: (String) -> Unit,
    /** A one-shot id for the question about this change, for [owner] ([ManageServer]'s questions). */
    private val ask: (owner: String, section: String, key: String, value: String) -> String,
    /** Whether [id] answers that question for [owner]; used up either way. */
    private val answered: (id: String?, owner: String, section: String, key: String, value: String) -> Boolean,
    /** What All panels asks beyond the settings; null where a test needs only those. */
    private val fleet: ManageFleet? = null,
    /** Detailed confirmation check distinguishing missing, expired and mismatched tokens. */
    private val checkAnswer: ((id: String?, owner: String, section: String, key: String, value: String) -> AnswerState)? = null,
    /** Issues a confirmation token together with its wall-clock expiry timestamp (ms). */
    private val askTicket: ((owner: String, section: String, key: String, value: String) -> Pair<String, Long>)? = null,
    /** Enrolled per-panel API clients (#4812). */
    private val clients: ClientStore = ClientStore(null),
    /** Pending owner-approved client enrollment requests (#4812). */
    private val enrollments: PendingEnrollments = PendingEnrollments(),
    /** Persistent idempotency journal for safe retries across disconnects and restarts (#4812). */
    private val idempotency: ApiIdempotency = ApiIdempotency(null),
    /** Panel log for bounded redacted log/diagnostics reads. */
    private val log: ManageLog? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val monoMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** Detailed outcome of checking a one-shot confirmation token. */
    enum class AnswerState { OK, MISSING, EXPIRED, MISMATCH }

    /** Authenticated caller context: either a full Home Assistant administrator or a scoped per-panel client. */
    private sealed class Caller {
        abstract val scopes: Set<ManageScope>
        abstract val owner: String
        abstract val displayName: String
        abstract val canManageClients: Boolean
        abstract fun authJson(): JSONObject

        class HaAdmin(val user: HaUser, val haBase: String, tokenHash: String) : Caller() {
            override val scopes: Set<ManageScope> = ManageScope.ALL
            override val owner: String = "api:$tokenHash"
            override val displayName: String = user.name
            override val canManageClients: Boolean = true
            override fun authJson(): JSONObject = JSONObject()
                .put("kind", "ha_admin")
                .put("user", user.name)
                .put("scopes", JSONArray(scopes.map { it.wire }.sorted()))
        }

        class Client(val client: ManageClient) : Caller() {
            override val scopes: Set<ManageScope> = client.scopes
            override val owner: String = "client:${client.id}"
            override val displayName: String = "client ${client.name}"
            override val canManageClients: Boolean = false
            override fun authJson(): JSONObject = JSONObject()
                .put("kind", "client")
                .put("client_id", client.id)
                .put("client_name", client.name)
                .put("service", client.service)
                .put("scopes", JSONArray(scopes.map { it.wire }.sorted()))
                .put("expires_at", isoUtc(client.expiresMs))
        }
    }

    /** Parsed request parameters from either `application/x-www-form-urlencoded` or `application/json`. */
    private class Params(val strings: Map<String, String>, val lists: Map<String, List<String>> = emptyMap()) {
        operator fun get(key: String): String? = strings[key]
        fun list(key: String): List<String>? = lists[key]
            ?: strings[key]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
    }

    private val enrollLimiter = PerAddress(ENROLL_PER_WINDOW, ENROLL_WINDOW_MS)
    private val directEnrollLimiter = PerAddress(DIRECT_ENROLL_PER_WINDOW, DIRECT_ENROLL_WINDOW_MS)

    fun handle(req: HttpRequest): HttpResponse {
        if (req.method == "OPTIONS") return HttpResponse(204, cors(req), ByteArray(0))
        if (req.method == "POST" && refusesShardPost(req.path)) return shardsUnavailable(req)

        // Unauthenticated public endpoints.
        if (req.path == HELLO && req.method == "GET") {
            val hi = JSONObject().put("api", VERSION).put("glassworks", true).put("model", host.model)
            return json(req, 200, if (requiredService(req) == ClientStore.DEFAULT_SERVICE) hi.put("enroll", EnrollGuide.json()) else hi)
        }
        if (req.path == CLIENTS_ENROLL) {
            if (req.method != "POST") return methodNotAllowed(req)
            return startEnrollment(req)
        }
        if (req.path == CLIENTS_ENROLL_POLL) {
            if (req.method != "POST") return methodNotAllowed(req)
            return pollEnrollment(req)
        }

        val more = fleet?.takeIf { it.takes(req.path) }
        val isClientRoute = req.path == CLIENTS || req.path == CLIENTS_SELF || req.path == CLIENTS_REVOKE || req.path.startsWith("$CLIENTS/")
        val isKnownRoute = req.path == SETTINGS || req.path == SETTINGS_PREVIEW || req.path == CAPABILITIES ||
            req.path == DIAGNOSTICS || req.path == LOGS || more != null || isClientRoute
        if (!isKnownRoute) return error(req, 404, "not_found", manageText("manage.error.notFound"))

        if (req.method != "GET" && req.method != "POST" && req.method != "DELETE") return methodNotAllowed(req)
        if (req.method == "DELETE" && !req.path.startsWith("$CLIENTS/")) return methodNotAllowed(req)

        // Direct HA-admin client enrollment validates fresh against Home Assistant and is rate-limited.
        val freshHa = req.path == CLIENTS && req.method == "POST"
        if (freshHa && !directEnrollLimiter.allow(req.remote ?: "?", monoMs())) {
            return error(
                req, 429, "rate_limited", manageText("manage.api.enrollmentRateLimit"),
                extra = mapOf("Retry-After" to (DIRECT_ENROLL_WINDOW_MS / 1000).toString()),
            )
        }

        val caller = when (val auth = authenticate(req, freshHa = freshHa)) {
            is AuthResult.Ok -> auth.caller
            is AuthResult.Denied -> return auth.response
        }
        val by = "${caller.displayName} (from ${from(req)})"

        // Client lifecycle routes.
        if (isClientRoute) return handleClientRoute(req, caller, by)

        // Parse request parameters for POST endpoints (supports form-encoded and JSON).
        val params = if (req.method == "POST") {
            parseParams(req) ?: return error(req, 400, "invalid_json", manageText("manage.api.invalidRequest"))
        } else {
            Params(emptyMap())
        }

        // Fleet endpoints (existing All panels + scoped programmatic clients).
        if (more != null) {
            if (more.requiresHaAdmin(req, params.strings) && caller !is Caller.HaAdmin) {
                return error(req, 403, "ha_admin_required", manageText("manage.api.clientsAdminOnly"))
            }
            val required = more.requiredScope(req, params.strings)
            requireScope(req, caller, required)?.let { return it }
            return answer(req, more.handle(req, by, params.strings, redactForClient = caller is Caller.Client))
        }

        return when (req.path) {
            CAPABILITIES -> {
                if (req.method != "GET") return methodNotAllowed(req)
                requireScope(req, caller, ManageScope.DIAGNOSTICS)?.let { return it }
                json(req, 200, capabilities(host.status(), caller))
            }
            DIAGNOSTICS -> {
                if (req.method != "GET") return methodNotAllowed(req)
                requireScope(req, caller, ManageScope.DIAGNOSTICS)?.let { return it }
                json(req, 200, diagnostics(req, host.status()))
            }
            LOGS -> {
                if (req.method != "GET") return methodNotAllowed(req)
                requireScope(req, caller, ManageScope.DIAGNOSTICS)?.let { return it }
                json(req, 200, logs(req))
            }
            SETTINGS_PREVIEW -> {
                if (req.method != "POST") return methodNotAllowed(req)
                requireScope(req, caller, ManageScope.DIAGNOSTICS)?.let { return it }
                previewChange(req, params, caller)
            }
            SETTINGS -> when (req.method) {
                "GET" -> {
                    requireScope(req, caller, ManageScope.DIAGNOSTICS)?.let { return it }
                    json(req, 200, settings(host.status(), req.query["section"], req.query["key"], redactValues = caller is Caller.Client))
                }
                "POST" -> {
                    requireScope(req, caller, ManageScope.SETTINGS)?.let { return it }
                    change(req, params, by, caller)
                }
                else -> methodNotAllowed(req)
            }
            else -> error(req, 404, "not_found", manageText("manage.error.notFound"))
        }
    }

    // ------------------------------------------------------------------ authentication & scopes

    private sealed class AuthResult {
        class Ok(val caller: Caller) : AuthResult()
        class Denied(val response: HttpResponse) : AuthResult()
    }

    private fun authenticate(req: HttpRequest, freshHa: Boolean): AuthResult {
        val service = requiredService(req)
            ?: return AuthResult.Denied(error(req, 403, "service_mismatch", manageText("manage.api.serviceMismatch")))
        val token = HaTokenCheck.bearer(req.headers["authorization"])
        if (token.isNullOrEmpty()) return AuthResult.Denied(askForToken(req, service, "unauthorized", UNAUTHORIZED))
        if (ClientStore.isClientToken(token)) {
            return when (val r = clients.lookup(token, haBase(), requiredService = service)) {
                is ClientStore.Lookup.Ok -> AuthResult.Ok(Caller.Client(r.client))
                ClientStore.Lookup.Expired -> AuthResult.Denied(
                    askForToken(req, service, "token_expired", manageText("manage.api.tokenExpired")),
                )
                ClientStore.Lookup.Revoked -> AuthResult.Denied(
                    askForToken(req, service, "token_revoked", manageText("manage.api.tokenRevoked")),
                )
                ClientStore.Lookup.AddressChanged -> {
                    enrollments.clear()
                    AuthResult.Denied(askForToken(req, service, "ha_address_changed", ADDRESS_CHANGED))
                }
                is ClientStore.Lookup.ServiceMismatch -> AuthResult.Denied(
                    error(req, 403, "service_mismatch", manageText("manage.api.serviceMismatch")),
                )
                ClientStore.Lookup.Unknown -> AuthResult.Denied(askForToken(req, service, "token_refused", UNAUTHORIZED))
            }
        }
        // Loopback shard services (e.g. MCP) only accept scoped per-panel gwc_ tokens, never HA admin tokens.
        if (service != ClientStore.DEFAULT_SERVICE) {
            return AuthResult.Denied(error(req, 401, "token_refused", REFUSED, BEARER_HEADER))
        }
        return when (val r = check.check(token, fresh = freshHa)) {
            // Bound to the address that confirmed the user, as the handoff is (CodeRabbit on #487): if it changed since, start again.
            is HaTokenCheck.Result.Ok -> if (r.haBase == haBase()?.trim()?.trimEnd('/')) {
                AuthResult.Ok(Caller.HaAdmin(r.user, r.haBase, SessionStore.hash(token)))
            } else {
                AuthResult.Denied(error(req, 401, "ha_address_changed", ADDRESS_CHANGED, BEARER_HEADER))
            }
            is HaTokenCheck.Result.NotAdmin -> AuthResult.Denied(
                error(req, 403, "not_admin", manageText("manage.api.admin", "name" to r.name)),
            )
            HaTokenCheck.Result.NoHa -> AuthResult.Denied(
                error(req, 409, "ha_not_configured", NO_HA),
            )
            HaTokenCheck.Result.Refused -> AuthResult.Denied(
                error(req, 401, "token_refused", REFUSED, BEARER_HEADER),
            )
            // Said apart from "no answer": All panels lets go of its token then, rather than send it again every minute.
            HaTokenCheck.Result.Gone -> AuthResult.Denied(
                json(req, 401, JSONObject().put("code", "token_refused").put("problem", REFUSED).put("refused", true), BEARER_HEADER),
            )
            HaTokenCheck.Result.Busy -> AuthResult.Denied(
                error(req, 503, "ha_busy", BUSY, mapOf("Retry-After" to "2")),
            )
        }
    }

    /**
     * 401 for a request with no token, or with a client token that doesn't work here (any more), and how to ask the
     * owner for one ([EnrollGuide]). Another service's caller gets no guide: MCP clients sign in with OAuth, and its
     * token would be the wrong one for them ([requiredService]).
     */
    private fun askForToken(req: HttpRequest, service: String, code: String, problem: String): HttpResponse {
        val body = JSONObject().put("code", code).put("problem", problem)
        if (service == ClientStore.DEFAULT_SERVICE) body.put("enroll", EnrollGuide.json())
        return json(req, 401, body, BEARER_HEADER)
    }

    /**
     * Service name enforced for `gwc_...` tokens on [req].
     *
     * LAN callers always authenticate against [ClientStore.DEFAULT_SERVICE] (`"manage-api"`), ignoring any
     * [SERVICE_HEADER] so an `mcp`-bound token cannot be used directly on the LAN Manage API. Only loopback calls
     * from on-panel shards (such as `shards/mcp` calling `127.0.0.1:8099`) may bind authentication to another service.
     */
    private fun requiredService(req: HttpRequest): String? {
        val raw = req.headers[SERVICE_HEADER]?.trim()?.takeIf { it.isNotEmpty() } ?: return ClientStore.DEFAULT_SERVICE
        if (!isLoopbackAddress(req.remote)) return ClientStore.DEFAULT_SERVICE
        return ClientStore.sanitizeService(raw)
    }

    private fun requireScope(req: HttpRequest, caller: Caller, required: ManageScope): HttpResponse? {
        if (required in caller.scopes) return null
        return json(
            req, 403,
            JSONObject()
                .put("code", "insufficient_scope")
                .put("required_scope", required.wire)
                .put("granted_scopes", JSONArray(caller.scopes.map { it.wire }.sorted()))
                .put("problem", manageText("manage.api.insufficientScope", "scope" to required.wire)),
        )
    }

    // ------------------------------------------------------------------ client enrollment & lifecycle

    private fun handleClientRoute(req: HttpRequest, caller: Caller, by: String): HttpResponse {
        if (req.path == CLIENTS_SELF) {
            return when (req.method) {
                "GET" -> json(
                    req, 200,
                    JSONObject()
                        .put("api", VERSION)
                        .put("schema_version", SCHEMA_VERSION)
                        .put("auth", caller.authJson())
                        .put("model", host.model)
                        .put("operations", operationsMatrix(caller)),
                )
                "DELETE" -> revokeClient(req, caller, by, "self")
                else -> methodNotAllowed(req)
            }
        }
        if (req.path == CLIENTS_REVOKE) {
            if (req.method != "POST") return methodNotAllowed(req)
            val params = parseParams(req) ?: return error(req, 400, "invalid_json", manageText("manage.api.invalidRequest"))
            val id = params["id"]?.trim().orEmpty()
            return revokeClient(req, caller, by, id.ifEmpty { "self" })
        }
        if (req.path.startsWith("$CLIENTS/")) {
            if (req.method != "DELETE") return methodNotAllowed(req)
            val id = req.path.removePrefix("$CLIENTS/").trim()
            if (id.isEmpty() || '/' in id) return error(req, 404, "not_found", manageText("manage.error.notFound"))
            return revokeClient(req, caller, by, id)
        }
        // /manage/api/clients
        if (!caller.canManageClients) {
            return error(req, 403, "ha_admin_required", manageText("manage.api.clientsAdminOnly"))
        }
        return when (req.method) {
            "GET" -> {
                val list = clients.list(haBase())
                json(
                    req, 200,
                    JSONObject()
                        .put("api", VERSION)
                        .put("schema_version", SCHEMA_VERSION)
                        .put("clients", JSONArray(list.map { it.json() })),
                )
            }
            "POST" -> enrollDirect(req, caller as Caller.HaAdmin, by)
            else -> methodNotAllowed(req)
        }
    }

    private fun enrollDirect(req: HttpRequest, admin: Caller.HaAdmin, by: String): HttpResponse {
        val params = parseParams(req) ?: return error(req, 400, "invalid_json", manageText("manage.api.invalidRequest"))
        val name = ClientStore.sanitizeName(params["name"])
            ?: return error(req, 422, "invalid_client_name", manageText("manage.api.invalidRequest"))
        val rawScopes = params.list("scopes")
            ?: return error(req, 422, "invalid_scope", manageText("manage.api.invalidRequest"))
        val scopes = ManageScope.parse(rawScopes)
            ?: return error(req, 422, "invalid_scope", manageText("manage.api.invalidRequest"))
        val service = ClientStore.sanitizeService(params["service"])
            ?: return error(req, 422, "invalid_service", manageText("manage.api.invalidRequest"))
        val ttlMs = parseTtlMs(params["expires_in"])
            ?: return error(req, 422, "invalid_ttl", manageText("manage.api.invalidRequest"))
        val (rawToken, client) = clients.createOrNull(name, scopes, admin.user.name, admin.haBase, ttlMs, service)
            ?: return error(req, 500, "persistence_failed", manageText("manage.auth.temporary"))
        logApi("$by enrolled API client ${client.name} (${client.id}, scopes: ${scopes.map { it.wire }.sorted().joinToString(", ")})")
        return json(
            req, 201,
            JSONObject()
                .put("api", VERSION)
                .put("schema_version", SCHEMA_VERSION)
                .put("token", rawToken)
                .put("client", client.json()),
        )
    }

    private fun startEnrollment(req: HttpRequest): HttpResponse {
        if (!enrollLimiter.allow(req.remote ?: "?", monoMs())) {
            return error(
                req, 429, "rate_limited", manageText("manage.api.enrollmentRateLimit"),
                extra = mapOf("Retry-After" to (ENROLL_WINDOW_MS / 1000).toString()),
            )
        }
        val params = parseParams(req) ?: return error(req, 400, "invalid_json", manageText("manage.api.invalidRequest"))
        val name = ClientStore.sanitizeName(params["name"])
            ?: return error(req, 422, "invalid_client_name", manageText("manage.api.invalidRequest"))
        val rawScopes = params.list("scopes")
            ?: return error(req, 422, "invalid_scope", manageText("manage.api.invalidRequest"))
        val scopes = ManageScope.parse(rawScopes)
            ?: return error(req, 422, "invalid_scope", manageText("manage.api.invalidRequest"))
        val service = ClientStore.sanitizeService(params["service"])
            ?: return error(req, 422, "invalid_service", manageText("manage.api.invalidRequest"))
        val ttlMs = parseTtlMs(params["expires_in"])
            ?: return error(req, 422, "invalid_ttl", manageText("manage.api.invalidRequest"))
        val started = enrollments.start(name, scopes, ttlMs, service, req.remote ?: "unknown")
            ?: return error(
                req, 429, "rate_limited", manageText("manage.api.enrollmentRateLimit"),
                extra = mapOf("Retry-After" to (ENROLL_WINDOW_MS / 1000).toString()),
            )
        val (pub, pollToken) = started
        logApi("API client ${pub.name} requested enrollment (${pub.verificationCode}, scopes: ${scopes.map { it.wire }.sorted().joinToString(", ")})")
        return json(
            req, 202,
            JSONObject()
                .put("api", VERSION)
                .put("schema_version", SCHEMA_VERSION)
                .put("status", "pending")
                .put("request_id", pub.id)
                .put("poll_token", pollToken)
                .put("verification_code", pub.verificationCode)
                .put("approval_url", "/${ManagePages.SECURITY}")
                .put("scopes", JSONArray(pub.scopes.map { it.wire }.sorted()))
                .put("expires_at", isoUtc(pub.expiresMs)),
        )
    }

    private fun pollEnrollment(req: HttpRequest): HttpResponse {
        val params = parseParams(req) ?: return error(req, 400, "invalid_json", manageText("manage.api.invalidRequest"))
        val requestId = params["request_id"]?.trim().orEmpty()
        val pollToken = params["poll_token"]?.trim().orEmpty()
        if (requestId.isEmpty() || pollToken.isEmpty()) {
            return error(req, 400, "invalid_request", manageText("manage.api.invalidRequest"))
        }
        return when (val r = enrollments.poll(requestId, pollToken)) {
            is PendingEnrollments.PollResult.Pending -> json(
                req, 202,
                JSONObject().put("status", "pending").put("code", "enrollment_pending").put("expires_at", isoUtc(r.expiresMs)),
            )
            is PendingEnrollments.PollResult.Approved -> json(
                req, 200,
                JSONObject()
                    .put("api", VERSION)
                    .put("schema_version", SCHEMA_VERSION)
                    .put("status", "approved")
                    .put("token", r.token)
                    .put("client", r.client.json()),
            )
            PendingEnrollments.PollResult.Denied -> error(req, 403, "enrollment_denied", manageText("manage.api.enrollmentDenied"))
            PendingEnrollments.PollResult.Expired -> error(req, 410, "enrollment_expired", manageText("manage.api.enrollmentExpired"))
            PendingEnrollments.PollResult.Unauthorized -> error(req, 401, "unauthorized", manageText("manage.api.invalidRequest"))
        }
    }

    private fun revokeClient(req: HttpRequest, caller: Caller, by: String, targetId: String): HttpResponse {
        val resolvedId = when {
            caller is Caller.Client && (targetId == "self" || targetId == caller.client.id) -> caller.client.id
            caller is Caller.Client -> return error(req, 403, "ha_admin_required", manageText("manage.api.clientsAdminOnly"))
            targetId == "self" -> return error(req, 422, "invalid_request", manageText("manage.api.invalidRequest"))
            else -> targetId
        }
        return when (clients.revoke(resolvedId)) {
            SessionStore.Revoked.DONE -> {
                logApi("$by revoked API client $resolvedId")
                json(req, 200, JSONObject().put("ok", true).put("revoked", resolvedId))
            }
            SessionStore.Revoked.NONE -> error(req, 404, "client_not_found", manageText("manage.api.clientNotFound"))
            SessionStore.Revoked.NOT_SAVED -> error(req, 500, "persistence_failed", manageText("manage.auth.temporary"))
        }
    }

    private fun parseTtlMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return ClientStore.DEFAULT_TTL_MS
        val seconds = raw.trim().toLongOrNull() ?: return null
        if (seconds <= 0) return null
        return seconds.coerceAtMost(ClientStore.MAX_TTL_MS / 1000L) * 1000L
    }

    // ------------------------------------------------------------------ capabilities & diagnostics

    private fun operationsMatrix(caller: Caller): JSONArray {
        val hasShardsApi = !refusesShardPost("/$SHARDS_PAGE")
        val canInstallUpdate = host.actions.canInstallUpdate
        val canInstallFrameUpdate = host.actions.canInstallFrameUpdate
        val canReboot = host.actions.canReboot
        val canControlSetup = host.actions.canControlSetup
        val hasScreen = host.screen != null
        val isHaAdmin = caller is Caller.HaAdmin
        return JSONArray().apply {
            fun op(
                id: String, method: String, path: String, scope: ManageScope?, available: Boolean = true,
                panelStep: Boolean = false, reasonCode: String? = null, haAdminOnly: Boolean = false,
            ) {
                put(
                    JSONObject()
                        .put("id", id)
                        .put("method", method)
                        .put("path", path)
                        .put("available_via_api", available)
                        .put("panel_step_required", panelStep)
                        .also { o ->
                            if (haAdminOnly) {
                                o.put("ha_admin_only", true)
                                o.put("permitted", available && isHaAdmin)
                            } else if (scope != null) {
                                o.put("scope", scope.wire)
                                o.put("permitted", available && scope in caller.scopes)
                            } else {
                                o.put("permitted", false)
                            }
                            if (reasonCode != null) o.put("reason_code", reasonCode)
                        },
                )
            }
            op("capabilities", "GET", CAPABILITIES, ManageScope.DIAGNOSTICS)
            op("health", "GET", ManageFleet.HEALTH, ManageScope.DIAGNOSTICS)
            op("diagnostics", "GET", DIAGNOSTICS, ManageScope.DIAGNOSTICS)
            op("logs", "GET", LOGS, ManageScope.DIAGNOSTICS)
            op("settings_read", "GET", SETTINGS, ManageScope.DIAGNOSTICS)
            op("settings_preview", "POST", SETTINGS_PREVIEW, ManageScope.DIAGNOSTICS)
            op("settings_write", "POST", SETTINGS, ManageScope.SETTINGS)
            op("backup_read", "GET", ManageFleet.BACKUP, ManageScope.DIAGNOSTICS)
            op("action_reload", "POST", ManageFleet.ACTION, ManageScope.ACTIONS)
            op("action_restart", "POST", ManageFleet.ACTION, ManageScope.ACTIONS)
            op("action_reboot", "POST", ManageFleet.ACTION, ManageScope.ACTIONS, available = canReboot, reasonCode = if (canReboot) null else "reboot_unavailable")
            op("action_identify", "POST", ManageFleet.IDENTIFY, ManageScope.ACTIONS, available = hasScreen, reasonCode = if (hasScreen) null else "screen_unavailable")
            op("action_check_updates", "POST", ManageFleet.ACTION, ManageScope.SOFTWARE)
            op("action_install_update", "POST", ManageFleet.ACTION, ManageScope.SOFTWARE, available = canInstallUpdate, reasonCode = if (canInstallUpdate) null else "no_update_available")
            op("action_install_frame", "POST", ManageFleet.ACTION, ManageScope.SOFTWARE, available = canInstallFrameUpdate, reasonCode = if (canInstallFrameUpdate) null else "no_frame_update_available")
            op("action_open_setup", "POST", ManageFleet.ACTION, null, available = canControlSetup, haAdminOnly = true, reasonCode = when {
                !canControlSetup -> "setup_unavailable"
                !isHaAdmin -> "ha_admin_required"
                else -> null
            })
            op("action_close_setup", "POST", ManageFleet.ACTION, null, available = canControlSetup, haAdminOnly = true, reasonCode = when {
                !canControlSetup -> "setup_unavailable"
                !isHaAdmin -> "ha_admin_required"
                else -> null
            })
            op("shards_official_install", "POST", ManageFleet.SHARDS, ManageScope.SOFTWARE, available = hasShardsApi, reasonCode = if (hasShardsApi) null else "shards_unavailable")
            op("screen_capture", "POST", ManageFleet.SCREEN, ManageScope.SCREEN, available = hasScreen, reasonCode = if (hasScreen) null else "screen_unavailable")
            // Explicitly declare Manage-UI-only or local-only operations so clients never guess or parse HTML.
            op("factory_reset", "POST", "/settings", null, available = false, panelStep = true, reasonCode = "physical_approval_required")
            op("wifi_change", "POST", "/settings", null, available = false, panelStep = true, reasonCode = "physical_approval_required")
            op("settings_pin", "POST", "/settings", null, available = false, panelStep = true, reasonCode = "local_only")
            op("credentials_write", "POST", "/settings", null, available = false, panelStep = true, reasonCode = "write_only_credential")
            op("third_party_shard_install", "POST", "/shards/upload", null, available = false, panelStep = true, reasonCode = "physical_approval_required")
            op("shard_remove", "POST", "/settings", null, available = false, panelStep = true, reasonCode = "physical_approval_required")
        }
    }

    private fun capabilities(status: PanelStatus, caller: Caller): JSONObject {
        val hasShardsApi = !refusesShardPost("/$SHARDS_PAGE")
        val canInstallUpdate = host.actions.canInstallUpdate
        val canInstallFrameUpdate = host.actions.canInstallFrameUpdate
        val canReboot = host.actions.canReboot
        val hasScreen = host.screen != null
        val ops = operationsMatrix(caller)

        val shardsById = LinkedHashMap<String, JSONObject>()
        for (sd in host.shardDiagnostics()) {
            shardsById[sd.id] = shardDiagnosticSummary(sd)
        }
        for (card in fleet?.offered(status).orEmpty()) {
            val offer = fleet?.offer(card)
            val existing = shardsById.getOrPut(card.id) {
                JSONObject()
                    .put("id", card.id)
                    .put("name", card.name)
                    .put("installed", false)
                    .put("enabled", false)
                    .put("running", false)
                    .put("has_diagnostics", false)
            }
            existing.put("catalog_offer", offer?.copyKey.orEmpty())
            existing.put("catalog_title", offer?.title.orEmpty())
            existing.put("catalog_working", card.working())
        }

        val panelCap = JSONObject()
            .put("name", status.name)
            .put("frame", status.frame)
            .put("model", host.model)
            .put("version", status.version)
            .put("uptime_ms", status.uptimeMs)
            .put("ha_configured", !status.haBase.isNullOrBlank())
            .put("legacy", status.legacy)
        ManageFleet.normalizedCommit(status.gitCommit)?.let { panelCap.put("git_commit", it) }
        status.display?.let { panelCap.put("display", ManageFleet.displayJson(it)) }

        return JSONObject()
            .put("api", VERSION)
            .put("schema_version", SCHEMA_VERSION)
            .put("panel", panelCap)
            .put("auth", caller.authJson())
            .put(
                "features",
                JSONObject()
                    .put("preview", true)
                    .put("idempotency", true)
                    .put("diagnostics", true)
                    .put("engine_diagnostics", true)
                    .put("shard_diagnostics", true)
                    .put("client_enrollment", true)
                    .put("screen", hasScreen)
                    .put("backup", true)
                    .put("shards", hasShardsApi)
                    .put("reboot", canReboot)
                    .put("install_update", canInstallUpdate)
                    .put("install_frame", canInstallFrameUpdate),
            )
            .put("operations", ops)
            .put("panes", JSONArray(status.panes.map(::paneJson)))
            .put("shards", JSONArray(shardsById.values.toList()))
    }

    private fun diagnostics(req: HttpRequest, status: PanelStatus): JSONObject {
        val now = clock()
        val shardFilter = req.query["shard"]?.trim()?.ifEmpty { null }
        val logLimit = (req.query["log_limit"]?.toIntOrNull() ?: DEFAULT_DIAGNOSTIC_LOGS).coerceIn(0, MAX_LOG_LIMIT)
        val logLevel = parseLogLevel(req.query["log_level"])
        val logSource = req.query["log_source"]?.trim().orEmpty()
        val logQuery = req.query["log_q"]?.trim().orEmpty().take(100)

        val haTile = status.tiles.firstOrNull { it.label == HA_TILE_LABEL }
        val haConnected = haTile?.tone == Tile.Tone.OK || haTile?.tone == Tile.Tone.WORKING
        val tiles = JSONArray(status.tiles.map { t ->
            JSONObject()
                .put("label", t.label)
                .put("value", Redact.text(t.inFile ?: t.value, keepAdbKeys = false))
                .put("detail", Redact.text(t.note ?: t.detail, keepAdbKeys = false))
                .put("tone", tileTone(t.tone))
        })

        val shardList = host.shardDiagnostics()
            .filter { shardFilter == null || it.id == shardFilter }
            .map(::shardDiagnosticFull)

        val logEntries = if (logLimit == 0) emptyList() else readLogs(logLevel, logSource, logQuery, logLimit, sinceMs = null)

        val panelDiag = JSONObject()
            .put("name", host.name) // not the name people gave the panel: diagnostics end up in public issues
            .put("frame", status.frame)
            .put("model", host.model)
            .put("version", status.version)
            .put("uptime_ms", status.uptimeMs)
            .put("ha_configured", !status.haBase.isNullOrBlank())
            .put("ha_connected", haConnected)
            .put("legacy", status.legacy)
        ManageFleet.normalizedCommit(status.gitCommit)?.let { panelDiag.put("git_commit", it) }
        status.display?.let { panelDiag.put("display", ManageFleet.displayJson(it)) }

        val out = JSONObject()
            .put("api", VERSION)
            .put("schema_version", SCHEMA_VERSION)
            .put("generated_at", isoUtc(now))
            .put("panel", panelDiag)
            .put("tiles", tiles)
            .put("panes", JSONArray(status.panes.map(::paneJson)))
            .put("shards", JSONArray(shardList))
            .put("logs", JSONArray(logEntries))

        host.engineDiagnostics()?.let { out.put("engine", engineDiagnosticJson(it)) }

        if (req.query["include_report"] == "1" || req.query["include_report"] == "true") {
            val raw = Redact.text(host.diagnostics(), keepAdbKeys = false)
            val truncated = raw.length > MAX_REPORT_CHARS
            out.put("report", if (truncated) raw.take(MAX_REPORT_CHARS) else raw)
            out.put("report_truncated", truncated)
        }
        return out
    }

    private fun logs(req: HttpRequest): JSONObject {
        val level = parseLogLevel(req.query["level"])
        val source = req.query["source"]?.trim().orEmpty()
        val query = req.query["q"]?.trim().orEmpty().take(100)
        val limit = (req.query["limit"]?.toIntOrNull() ?: DEFAULT_LOG_LIMIT).coerceIn(1, MAX_LOG_LIMIT)
        val sinceMs = req.query["since_ms"]?.toLongOrNull()
        val fetched = readRawLogs(level, source, query, limit + 1, sinceMs)
        val truncated = fetched.size > limit
        val entries = fetched.take(limit).map(::logEntryJson)
        return JSONObject()
            .put("api", VERSION)
            .put("schema_version", SCHEMA_VERSION)
            .put("entries", JSONArray(entries))
            .put("truncated", truncated)
    }

    private fun readLogs(level: LogEntry.Level, source: String, query: String, limit: Int, sinceMs: Long?): List<JSONObject> =
        readRawLogs(level, source, query, limit, sinceMs).map(::logEntryJson)

    private fun readRawLogs(level: LogEntry.Level, source: String, query: String, limit: Int, sinceMs: Long?): List<LogEntry> {
        val store = log ?: return emptyList()
        val src = source.lowercase()
        val q = query.trim().lowercase()
        // Never pass user query into unredacted ManageLog.read (keepAdbKeys=true on disk): redact first, then filter.
        val raw = store.read(level = level, search = "", limit = maxOf(limit * 4, 2_000))
        return raw.asSequence()
            .filter { sinceMs == null || it.timeMs >= sinceMs }
            .filter { src.isEmpty() || it.source.equals(src, ignoreCase = true) }
            .map { it.copy(text = Redact.text(it.text, keepAdbKeys = false)) }
            .filter { q.isEmpty() || it.text.lowercase().contains(q) || it.source.lowercase().contains(q) }
            .take(limit)
            .toList()
    }

    private fun logEntryJson(e: LogEntry): JSONObject = JSONObject()
        .put("time_ms", e.timeMs)
        .put("time", isoUtc(e.timeMs))
        .put("level", e.level.name.lowercase())
        .put("source", e.source)
        .put("text", Redact.text(e.text, keepAdbKeys = false))

    private fun parseLogLevel(raw: String?): LogEntry.Level = when (raw?.trim()?.lowercase()) {
        "warning", "warn" -> LogEntry.Level.WARNING
        "error", "err" -> LogEntry.Level.ERROR
        else -> LogEntry.Level.INFO
    }

    private fun paneJson(p: PaneRow): JSONObject = JSONObject()
        .put("id", p.id)
        .put("title", p.title)
        .put("state", paneKindWire(p.state.kind))
        .put("problem", p.state.kind == PaneState.Kind.PROBLEM)
        .put("detail", Redact.text(p.state.detail, keepAdbKeys = false))
        .also { if (p.sectionId != null) it.put("section_id", p.sectionId) }

    private fun paneKindWire(kind: PaneState.Kind): String = when (kind) {
        PaneState.Kind.RUNNING -> "running"
        PaneState.Kind.OFF -> "off"
        PaneState.Kind.CANT_RUN -> "cant_run"
        PaneState.Kind.PROBLEM -> "problem"
        PaneState.Kind.UNKNOWN -> "unknown"
    }

    private fun tileTone(t: Tile.Tone?): String = when (t) {
        Tile.Tone.OK -> "ok"
        Tile.Tone.WORKING -> "work"
        Tile.Tone.PROBLEM -> "bad"
        Tile.Tone.OFF, null -> "off"
    }

    private fun shardDiagnosticSummary(sd: ShardDiagnostic): JSONObject = JSONObject()
        .put("id", sd.id)
        .put("name", sd.name)
        .put("version", sd.version)
        .put("installed", sd.installed)
        .put("enabled", sd.enabled)
        .put("running", sd.running)
        .put("uses", JSONArray(sd.uses))
        .put("has_diagnostics", sd.snapshot != null)
        .also { o ->
            if (sd.statusState != null) o.put("status_state", sd.statusState)
            if (sd.statusText != null) o.put("status_text", Redact.text(sd.statusText, keepAdbKeys = false))
            sd.snapshot?.let { o.put("diagnostics_schema", it.schemaVersion) }
        }

    private fun shardDiagnosticFull(sd: ShardDiagnostic): JSONObject = shardDiagnosticSummary(sd).also { o ->
        sd.snapshot?.let { snap ->
            val fields = JSONObject()
            for ((k, v) in snap.fields) {
                fields.put(k, if (Redact.isSensitiveKey(k)) "<removed>" else Redact.text(v, keepAdbKeys = false))
            }
            o.put(
                "diagnostics",
                JSONObject()
                    .put("schema_version", snap.schemaVersion)
                    .put("state", snap.state)
                    .put("summary", Redact.text(snap.summary, keepAdbKeys = false))
                    .put("updated_at", if (snap.updatedAtMs > 0L) isoUtc(snap.updatedAtMs) else JSONObject.NULL)
                    .put("truncated", snap.truncated)
                    .put("fields", fields),
            )
        }
    }

    private fun engineDiagnosticJson(ed: EngineDiagnostic): JSONObject {
        fun safe(text: String) = Redact.text(text, keepAdbKeys = false)
        fun viewJson(v: dev.glassworks.engine.ViewDrawing): JSONObject {
            val mode = when {
                v.frontend != null -> "frontend"
                v.islands.isEmpty() -> "native"
                else -> "mixed"
            }
            val islandsCapped = v.islands.size > MAX_ENGINE_ISLANDS
            val islandsArr = JSONArray(
                v.islands.take(MAX_ENGINE_ISLANDS).map { c ->
                    JSONObject()
                        .put("where", safe(c.where))
                        .put("why", safe(c.why))
                },
            )
            return JSONObject()
                .put("name", safe(v.name))
                .put("mode", mode)
                .put("island_count", v.islands.size)
                .put("islands", islandsArr)
                .apply {
                    v.frontend?.let { put("fallback_reason", safe(it)) }
                    if (islandsCapped) put("islands_truncated", true)
                }
        }

        val drawing = ed.drawing.takeIf { ed.vitroActive }
        val allViews = drawing?.views.orEmpty()
        val viewsCapped = allViews.size > MAX_ENGINE_VIEWS
        val allIconSets = drawing?.unreadIconSets.orEmpty()
        val iconSetsCapped = allIconSets.size > MAX_ENGINE_ICON_SETS

        return JSONObject()
            .put("name", safe(ed.name))
            .put("vitro_enabled", ed.vitroEnabled)
            .put("vitro_active", drawing != null)
            .put("sentinel_disabled", ed.sentinelDisabled)
            .put("views", JSONArray(allViews.take(MAX_ENGINE_VIEWS).map(::viewJson)))
            .put("unread_icon_sets", JSONArray(allIconSets.take(MAX_ENGINE_ICON_SETS).map(::safe)))
            .apply {
                drawing?.shown?.let { put("shown", viewJson(it)) }
                if (viewsCapped) put("views_truncated", true)
                if (iconSetsCapped) put("unread_icon_sets_truncated", true)
            }
    }

    // ------------------------------------------------------------------ preview & apply settings

    private fun previewChange(req: HttpRequest, f: Params, caller: Caller): HttpResponse {
        val status = host.status()
        val sectionId = f["section"].orEmpty()
        val section = copySections(status).firstOrNull { it.id == sectionId }
        val key = copyKey(sectionId, f["key"].orEmpty())
        val path = f["path"]
        val found = section?.let { s -> copyItems(s).firstOrNull { if (path != null) it.path == path else it.key == key } }
            ?: return json(
                req, 404,
                JSONObject()
                    .put("code", "setting_missing")
                    .put("missing", true)
                    .put("problem", manageText("manage.api.missing")),
            )
        val item = found.item
        val resolvedKey = found.key
        val raw = f["value"].orEmpty().trim()
        val currentMeta = item(resolvedKey, item, redactValues = caller is Caller.Client)
        val currentJson = JSONObject()
            .also { o ->
                if (currentMeta != null) {
                    if (currentMeta.has("value")) o.put("value", currentMeta.getString("value"))
                    if (currentMeta.has("shown")) o.put("shown", currentMeta.getString("shown"))
                    if (currentMeta.has("set")) o.put("set", currentMeta.getBoolean("set"))
                }
            }
        val canWrite = ManageScope.SETTINGS in caller.scopes

        fun base(statusName: String) = JSONObject()
            .put("api", VERSION)
            .put("schema_version", SCHEMA_VERSION)
            .put("section", section.id)
            .put("key", resolvedKey)
            .put("kind", kindOf(item))
            .put("status", statusName)
            .put("caller_permitted", canWrite)
            .put("current", currentJson)

        val blocked = blockReason(section.id, item, resolvedKey, isClient = caller is Caller.Client)
        if (blocked != null) {
            return json(
                req, 200,
                base("blocked")
                    .put("valid", false)
                    .put("allowed", false)
                    .put("panel_step_required", blocked.panelStepRequired)
                    .put("reason_code", blocked.code)
                    .put("problem", blocked.problem),
            )
        }

        val validated = when (val v = SettingsChange.validate(item, raw)) {
            is SettingsChange.Validation.Invalid -> return json(
                req, 200,
                base("invalid")
                    .put("valid", false)
                    .put("allowed", true)
                    .put("panel_step_required", false)
                    .put("reason_code", v.code)
                    .put("problem", v.problem),
            )
            is SettingsChange.Validation.Ok -> v
        }

        val currentVal = currentMeta?.optString("value")
        val changed = currentVal != validated.normalized
        val restarts = changed && SettingsChange.restarts(item)
        val proposedShown = if (item is SettingsItem.Switch) {
            if (validated.normalized == "on") manageText("manage.on") else manageText("manage.off")
        } else {
            validated.shown
        }
        val q = if (changed) question(item, validated.normalized) else null
        val statusName = when {
            !canWrite -> "insufficient_scope"
            !changed -> "unchanged"
            q != null -> "approval_required"
            else -> "ready"
        }
        val body = base(statusName)
            .put("valid", true)
            .put("allowed", true)
            .put("panel_step_required", false)
            .put("proposed", JSONObject().put("value", validated.normalized).put("shown", proposedShown))
            .put("changed", changed)
            .put("restarts", restarts)
            .put("requires_confirmation", q != null)
        if (!canWrite) {
            body.put("reason_code", "insufficient_scope")
            body.put("problem", manageText("manage.api.insufficientScope", "scope" to ManageScope.SETTINGS.wire))
        }
        if (q != null) {
            val confirm = JSONObject()
                .put("title", q.title)
                .put("detail", q.detail)
                .put("action", q.action)
            if (canWrite) {
                val (id, expiresAt) = issueAsk(caller.owner, section.id, resolvedKey, validated.normalized)
                confirm.put("id", id)
                if (expiresAt != null) confirm.put("expires_at", isoUtc(expiresAt))
            }
            body.put("confirmation", confirm)
        }
        return json(req, 200, body)
    }

    private fun change(req: HttpRequest, f: Params, by: String, caller: Caller): HttpResponse {
        val owner = caller.owner
        if (f["section"] == SHARDS_PAGE && refusesShardPost("/$SHARDS_PAGE")) return shardsUnavailable(req)
        val status = host.status()
        val sectionId = f["section"].orEmpty()
        val section = copySections(status).firstOrNull { it.id == sectionId }
        // By its copy key, the same on every panel (`key`); or, asked for by its titles in this panel's language, by its
        // path (`path`). Each is looked for in its own space: a title path never stands for another item's key.
        val key = copyKey(sectionId, f["key"].orEmpty())
        val path = f["path"]
        val raw = f["value"].orEmpty().trim()
        val requestId = ApiIdempotency.validId(req.headers["idempotency-key"] ?: f["request_id"])
        val found = section?.let { s -> copyItems(s).firstOrNull { if (path != null) it.path == path else it.key == key } }
        if (found == null) {
            // Replay an already-completed write even if the setting later disappeared or was disabled.
            if (requestId != null) {
                val fallbackFp = ApiIdempotency.fingerprint("POST", SETTINGS, sectionId, path ?: key, raw)
                when (val seen = idempotency.lookup(owner, requestId, fallbackFp)) {
                    is ApiIdempotency.Result.Hit -> return json(req, seen.status, JSONObject(seen.body.toString()).put("replayed", true))
                    ApiIdempotency.Result.Conflict -> return error(req, 409, "idempotency_conflict", manageText("manage.api.idempotencyConflict"))
                    ApiIdempotency.Result.Miss -> Unit
                }
            }
            return json(
                req, 404,
                JSONObject()
                    .put("code", "setting_missing")
                    .put("problem", manageText("manage.api.missing"))
                    .put("missing", true),
            )
        }
        val item = found.item
        val resolvedKey = found.key
        val askKey = if (path != null && key.isEmpty()) resolvedKey else key
        val blocked = blockReason(section.id, item, resolvedKey, isClient = caller is Caller.Client)
        if (blocked != null) {
            return json(
                req, if (blocked.code == "ha_admin_required") 403 else 422,
                JSONObject()
                    .put("code", blocked.code)
                    .put("panel_step_required", blocked.panelStepRequired)
                    .put("problem", blocked.problem),
            )
        }

        val validated = SettingsChange.validate(item, raw)
        if (validated is SettingsChange.Validation.Invalid) {
            logApi("$by couldn't change ${what(section, resolvedKey)}: ${validated.problem}")
            return json(
                req, 422,
                JSONObject()
                    .put("code", validated.code)
                    .put("problem", validated.problem),
            )
        }
        val ok = validated as SettingsChange.Validation.Ok
        val normalized = ok.normalized

        fun runChange(): Triple<Int, JSONObject, Boolean> {
            val beforeItem = item(resolvedKey, item)
            val beforeValue = beforeItem?.optString("value")
            // Do not skip Text setters on value equality: a failed sound URL can still be displayed as current value.
            if (item !is SettingsItem.Text && beforeValue == normalized) {
                val body = JSONObject()
                    .put("ok", true)
                    .put("status", "unchanged")
                    .put("changed", false)
                    .put("restart", false)
                    .put("section", section.id)
                    .put("key", resolvedKey)
                    .put("value", normalized)
                    .put("shown", beforeItem.optString("shown"))
                return Triple(200, body, true)
            }

            val what = what(section, askKey)
            val q = question(item, normalized)
            if (q != null) {
                val state = verifyAnswer(f["answer"], owner, section.id, askKey, normalized)
                if (state != AnswerState.OK) {
                    val (freshId, expiresAt) = issueAsk(owner, section.id, askKey, normalized)
                    val askObj = JSONObject()
                        .put("title", q.title)
                        .put("detail", q.detail)
                        .put("action", q.action)
                        .put("id", freshId)
                        .also { if (expiresAt != null) it.put("expires_at", isoUtc(expiresAt)) }
                    val body = JSONObject().put("ask", askObj)
                    when (state) {
                        AnswerState.MISSING -> body.put("code", "confirmation_required").put("status", "approval_required")
                        AnswerState.EXPIRED -> body.put("code", "approval_expired").put("status", "approval_expired")
                            .put("problem", manageText("manage.api.approvalExpired"))
                        AnswerState.MISMATCH -> body.put("code", "approval_mismatch").put("status", "approval_mismatch")
                            .put("problem", manageText("manage.api.approvalMismatch"))
                        AnswerState.OK -> Unit
                    }
                    return Triple(409, body, false)
                }
            }

            val problem = apply(item, normalized)
            return when (problem) {
                pending -> {
                    logApi("$by changed $what (still applying)")
                    val body = JSONObject()
                        .put("pending", true)
                        .put("status", "pending")
                        .put("section", section.id)
                        .put("key", resolvedKey)
                    Triple(202, body, false)
                }
                null -> {
                    logApi("$by changed $what")
                    val afterItem = item(resolvedKey, item, redactValues = caller is Caller.Client)
                    val body = JSONObject()
                        .put("ok", true)
                        .put("status", "applied")
                        .put("changed", true)
                        .put("restart", SettingsChange.restarts(item))
                        .put("section", section.id)
                        .put("key", resolvedKey)
                        .put("value", afterItem?.optString("value") ?: normalized)
                        .put("shown", afterItem?.optString("shown") ?: ok.shown)
                    Triple(200, body, true)
                }
                else -> {
                    logApi("$by couldn't change $what: $problem")
                    Triple(422, JSONObject().put("code", "apply_failed").put("problem", problem), false)
                }
            }
        }

        if (requestId == null) {
            val (code, body, _) = runChange()
            return json(req, code, body)
        }
        val fingerprint = ApiIdempotency.fingerprint("POST", SETTINGS, section.id, resolvedKey, normalized)
        val rawFingerprint = ApiIdempotency.fingerprint("POST", SETTINGS, sectionId, path ?: key, raw)
        return idempotency.execute(
            owner = owner,
            requestId = requestId,
            fingerprint = fingerprint,
            altFingerprint = rawFingerprint,
            onHit = { statusCode, body -> json(req, statusCode, JSONObject(body.toString()).put("replayed", true)) },
            onConflict = { error(req, 409, "idempotency_conflict", manageText("manage.api.idempotencyConflict")) },
            onPersistenceFailed = { error(req, 500, "persistence_failed", manageText("manage.auth.temporary")) },
            action = ::runChange,
            onResult = { statusCode, body -> json(req, statusCode, body) },
        )
    }

    private fun issueAsk(owner: String, section: String, key: String, value: String): Pair<String, Long?> =
        askTicket?.invoke(owner, section, key, value) ?: (ask(owner, section, key, value) to null)

    private fun verifyAnswer(token: String?, owner: String, section: String, key: String, value: String): AnswerState {
        if (checkAnswer != null) return checkAnswer.invoke(token, owner, section, key, value)
        if (token.isNullOrEmpty()) return AnswerState.MISSING
        return if (answered(token, owner, section, key, value)) AnswerState.OK else AnswerState.MISMATCH
    }

    private data class BlockReason(val code: String, val problem: String, val panelStepRequired: Boolean)

    private fun blockReason(sectionId: String, item: SettingsItem, resolvedKey: String? = null, isClient: Boolean = false): BlockReason? = when {
        sectionId == SHARDS_PAGE && refusesShardPost("/$SHARDS_PAGE") ->
            BlockReason("shards_unavailable", manageText("manage.shards.unavailable"), panelStepRequired = false)
        item is SettingsItem.SignIn ->
            BlockReason("write_only_credential", manageText("manage.api.local"), panelStepRequired = true)
        item is SettingsItem.Wifi ->
            BlockReason("physical_approval_required", manageText("manage.api.local"), panelStepRequired = true)
        item is SettingsItem.Action -> BlockReason(
            if (item.needsCode) "physical_approval_required" else "local_only",
            manageText("manage.api.local"),
            panelStepRequired = true,
        )
        isClient && isTrustedHttpHosts(item, resolvedKey) ->
            BlockReason("ha_admin_required", manageText("manage.api.clientsAdminOnly"), panelStepRequired = false)
        isPerPanel(item) ->
            BlockReason("per_panel_protected", PER_PANEL, panelStepRequired = true)
        else -> null
    }

    private fun parseParams(req: HttpRequest): Params? {
        val ct = req.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
        if (ct == "application/json") {
            if (req.body.isEmpty()) return Params(emptyMap())
            val obj = runCatching { JSONObject(String(req.body, Charsets.UTF_8)) }.getOrNull() ?: return null
            val strings = LinkedHashMap<String, String>()
            val lists = LinkedHashMap<String, List<String>>()
            for (k in obj.keys()) {
                when (val v = obj.opt(k)) {
                    null, JSONObject.NULL -> Unit
                    is JSONArray -> lists[k] = (0 until v.length()).mapNotNull { i ->
                        when (val elem = v.opt(i)) {
                            null, JSONObject.NULL -> null
                            else -> elem.toString()
                        }
                    }
                    else -> strings[k] = v.toString()
                }
            }
            return Params(strings, lists)
        }
        return Params(req.form)
    }

    private fun logApi(line: String) = event(line)

    private fun answer(req: HttpRequest, a: ManageFleet.Answer): HttpResponse =
        if (a.bytes == null) json(req, a.status, a.json ?: JSONObject(), a.headers)
        else HttpResponse(a.status, head(req, a.type) + a.headers, a.bytes)

    private fun shardsUnavailable(req: HttpRequest) =
        error(req, 403, "shards_unavailable", manageText("manage.shards.unavailable"))

    private fun methodNotAllowed(req: HttpRequest) =
        error(req, 405, "method_not_allowed", manageText("manage.error.notAllowed"))

    private fun error(req: HttpRequest, status: Int, code: String, problem: String, extra: Map<String, String> = emptyMap()) =
        json(req, status, JSONObject().put("code", code).put("problem", problem), extra)

    private fun json(req: HttpRequest, status: Int, body: JSONObject, extra: Map<String, String> = emptyMap()) =
        HttpResponse(status, head(req, "application/json; charset=utf-8") + extra, body.toString().toByteArray(Charsets.UTF_8))

    private fun head(req: HttpRequest, type: String) =
        mapOf("Content-Type" to type, "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + cors(req)

    private fun cors(req: HttpRequest): Map<String, String> = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Methods" to "GET, POST, DELETE, OPTIONS",
        "Access-Control-Allow-Headers" to "Authorization, Content-Type, Idempotency-Key",
        "Access-Control-Max-Age" to "600",
        // A page on another panel reads the busy answer's wait; a cross-origin script sees no other header (CodeRabbit on #488).
        "Access-Control-Expose-Headers" to "Retry-After, ${ManageFleet.ASLEEP}",
    ) + if (req.headers["access-control-request-private-network"] == "true" && localOrigin(req.headers["origin"])) mapOf("Access-Control-Allow-Private-Network" to "true") else emptyMap()

    companion object {
        const val PREFIX = "/manage/api/"
        const val SETTINGS = "/manage/api/settings"
        const val SETTINGS_PREVIEW = "/manage/api/settings/preview"
        const val HELLO = "/manage/api/hello"
        const val CAPABILITIES = "/manage/api/capabilities"
        const val DIAGNOSTICS = "/manage/api/diagnostics"
        const val LOGS = "/manage/api/logs"
        const val CLIENTS = "/manage/api/clients"
        const val CLIENTS_SELF = "/manage/api/clients/self"
        const val CLIENTS_REVOKE = "/manage/api/clients/revoke"
        const val CLIENTS_ENROLL = "/manage/api/clients/enroll"
        const val CLIENTS_ENROLL_POLL = "/manage/api/clients/enroll/poll"

        /** Loopback-only header used by on-panel shards (such as `shards/mcp`) to bind auth to their service name. */
        const val SERVICE_HEADER = "x-glassworks-service"

        /** Service identifier bound to enrolled MCP shard clients (#4813). */
        const val MCP_SERVICE = "mcp"

        /** Bumped when a page on an older panel couldn't read the answer any more. */
        const val VERSION = 1

        /** Schema version for the extended Manage API (#4812). Older panels lack `/manage/api/capabilities`. */
        const val SCHEMA_VERSION = 2

        private const val DEFAULT_LOG_LIMIT = 100
        private const val DEFAULT_DIAGNOSTIC_LOGS = 50
        private const val MAX_LOG_LIMIT = 200
        private const val MAX_REPORT_CHARS = 64 * 1024
        private const val MAX_ENGINE_VIEWS = 64
        private const val MAX_ENGINE_ISLANDS = 32
        private const val MAX_ENGINE_ICON_SETS = 32
        private const val ENROLL_PER_WINDOW = 6
        private const val ENROLL_WINDOW_MS = 60_000L
        private const val DIRECT_ENROLL_PER_WINDOW = 10
        private const val DIRECT_ENROLL_WINDOW_MS = 60_000L
        private val BEARER_HEADER = mapOf("WWW-Authenticate" to "Bearer")
        private const val HA_TILE_LABEL = "Home Assistant"

        private fun isTrustedHttpHosts(item: SettingsItem, resolvedKey: String? = null): Boolean {
            if (item !is SettingsItem.Text) return false
            val title = dev.glassworks.settings.settingsText("settings.dashboard.hosts")
            val wireKey = dev.glassworks.settings.copyKeys("dashboard")[title]
            return item.title == title || (wireKey != null && (resolvedKey == wireKey || item.copyKey == wireKey))
        }

        val REFUSED: String get() = manageText("manage.api.refused")
        val UNAUTHORIZED: String get() = manageText("manage.api.unauthorized")
        val NO_HA: String get() = manageText("manage.api.address")
        val PER_PANEL: String get() = manageText("manage.api.perPanel")
        val ADDRESS_CHANGED: String get() = manageText("manage.api.changed")
        val BUSY: String get() = manageText("manage.api.busy")

        /**
         * Whether [remote] is a loopback IP literal (`127.0.0.0/8` or `::1`). Numeric literals only: never performs DNS.
         */
        fun isLoopbackAddress(remote: String?): Boolean {
            val host = remote?.trim()?.trim('[', ']')?.substringBefore('%')?.ifEmpty { return false } ?: return false
            if (host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true
            val ipv4Literal = host.all { it.isDigit() || it == '.' }
            val ipv6Literal = ':' in host && host.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
            if (!ipv4Literal && !ipv6Literal) return false
            return runCatching { java.net.InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
        }

        /**
         * Whether a page at [origin] is on the local network: its host is a private, link-local or loopback IP
         * address, `localhost` or an mDNS `.local` name. Only such a page gets Chrome's private-network permission;
         * a public site's page doesn't, whatever it holds. Names aren't resolved here.
         */
        fun localOrigin(origin: String?): Boolean {
            val host = try { java.net.URI(origin ?: return false).host } catch (_: Exception) { null }?.trim('[', ']')?.lowercase()?.trimEnd('.') ?: return false
            if (host == "localhost" || host.endsWith(".local")) return true
            val literal = host.all { it.isDigit() || it == '.' } || (':' in host && host.all { it.isLetterOrDigit() || it == ':' || it == '.' })
            if (!literal) return false
            return runCatching { HaSignIn.isLocalAddress(java.net.InetAddress.getByName(host)) }.getOrDefault(false)
        }

        internal class CopyItem(val key: String, val path: String, val item: SettingsItem)

        /** 1.2 clients match keys exactly. Moving the switch into Sounds changed its key in the 1.3 betas. */
        internal fun copyKey(section: String, key: String): String =
            if (section == "assist" && key == "sounds/wake-sound") "On screen/Wake sound" else key

        /**
         * [section]'s changeable items with their copy keys: each step's own key ([dev.glassworks.pane.copyKey]) where it
         * has one, else the core's English title for its own sections ([copyKeys]), else the title as it reads now.
         */
        internal fun copyItems(section: SettingsSection): List<CopyItem> =
            SettingsChange.keyed(section, keyFallback(section.id)).map { CopyItem(copyKey(section.id, it.key), it.path, it.item) }
                // The theme after the colors, each of which picks Custom ([CoreSettings.THEME_KEY]). Older versions write in this order.
                .sortedBy { setLast(section.id, it.key) }

        /** Whether [key] is what others in [section] change along with them: whoever sets them all sets it last. */
        internal fun setLast(section: String, key: String) = section == CoreSettings.APPEARANCE && key == CoreSettings.THEME_KEY

        /**
         * A key step for a title in section [sectionId], for a step with no copy key: the core's English title for its
         * own sections ([copyKeys], their names before catalogs), else the title as it reads now.
         */
        internal fun keyFallback(sectionId: String): (String) -> String {
            val keys = copyKeys(sectionId)
            return { title -> keys[title] ?: title }
        }

        /** The item at copy key [key] in [section], as the Manage page and the API name it; null when it has none now. */
        internal fun find(section: SettingsSection, key: String): SettingsItem? =
            copyItems(section).firstOrNull { it.key == copyKey(section.id, key) }?.item

        // API v1 matches settings by section id AND key across versions. Only the wire format
        // keeps Vitro under "labs". Both sections use the dashboard's current display title.
        internal fun copySections(status: PanelStatus): List<SettingsSection> = status.sections.flatMap { section ->
            if (section.id != "dashboard") return@flatMap listOf(status.apiRows[section.id]?.let { withApiRows(section, it) } ?: section)
            val (vitro, others) = section.items.partition { it.copyKey == CoreSettings.VITRO_KEY || it.copyKey == CoreSettings.CARD_SCRIPTS_KEY }
            if (vitro.isEmpty()) listOf(section) else listOf(
                SettingsSection(section.id, section.title, others),
                SettingsSection("labs", section.title, vitro),
            )
        }

        /** [section] with [rows], each in place of the page's own with its key, or after the others. */
        private fun withApiRows(section: SettingsSection, rows: List<SettingsItem>): SettingsSection {
            val byKey = rows.associateBy { it.copyKey }
            val here = section.items.mapNotNull { it.copyKey }.toSet()
            return SettingsSection(section.id, section.title, section.items.map { i -> i.copyKey?.let(byKey::get) ?: i } + rows.filter { it.copyKey !in here })
        }

        private fun isPerPanel(i: SettingsItem): Boolean =
            (i is SettingsItem.Text && i.perPanel) || (i is SettingsItem.Choice && i.perPanel) || (i is SettingsItem.Switch && i.perPanel)

        private fun kindOf(i: SettingsItem): String = when (i) {
            is SettingsItem.Switch -> "switch"
            is SettingsItem.Slider -> "slider"
            is SettingsItem.Duration -> "duration"
            is SettingsItem.TimeRange -> "time-range"
            is SettingsItem.Choice -> "choice"
            is SettingsItem.Text -> "text"
            is SettingsItem.SignIn -> "sign-in"
            is SettingsItem.Action -> "action"
            is SettingsItem.Wifi -> "wifi"
            else -> "other"
        }

        /** Every section with something to change, and its items, as [item] lists them. Optional [sectionFilter] and [keyFilter]. */
        fun settings(status: PanelStatus, sectionFilter: String? = null, keyFilter: String? = null, redactValues: Boolean = false): JSONObject = JSONObject()
            .put("api", VERSION).put("name", status.name).put("frame", status.frame).put("version", status.version)
            .put("sections", JSONArray().also { out ->
                for (s in copySections(status)) {
                    if (!sectionFilter.isNullOrEmpty() && s.id != sectionFilter) continue
                    val items = copyItems(s).mapNotNull { row ->
                        if (!keyFilter.isNullOrEmpty() && row.key != copyKey(s.id, keyFilter) && row.path != keyFilter) return@mapNotNull null
                        item(row.key, row.item, redactValues)?.also { if (row.path != row.key) it.put("path", row.path) }
                    }
                    if (items.isNotEmpty()) out.put(JSONObject().put("id", s.id).put("title", s.title).put("items", JSONArray(items)))
                }
            })

        /** One changeable item, or null for an action or one whose value can't be read now. */
        fun item(key: String, i: SettingsItem, redactValues: Boolean = false): JSONObject? = runCatching {
            val o = JSONObject().put("key", key).put("title", SettingsChange.titleOf(i))
            when (i) {
                is SettingsItem.Switch -> i.value().let { on ->
                    o.put("kind", "switch").put("value", if (on) "on" else "off")
                        .put("shown", if (on) manageText("manage.on") else manageText("manage.off"))
                        .put("restarts", i.restartsApp)
                        .put("writable", !i.perPanel)
                }
                    .also { if (i.perPanel) it.put("copy", false).put("local_only", true).put("reason_code", "per_panel_protected") }
                    .also { if (i.detail.isNotBlank()) it.put("hint", i.detail) }
                is SettingsItem.Slider -> i.value().let { v ->
                    o.put("kind", "slider").put("value", SettingsChange.plain(v)).put("shown", i.shown(v))
                        .put("min", SettingsChange.plain(i.min)).put("max", SettingsChange.plain(i.max)).put("step", SettingsChange.plain(i.step))
                        .put("writable", true)
                }
                is SettingsItem.Duration -> i.value().let { v ->
                    o.put("kind", "duration").put("value", v.toString()).put("shown", i.shown(v))
                        .put("choices", JSONArray(i.choices))
                        .put("names", JSONArray(i.choices.map(i.shown)))
                        .also { o -> i.takes?.let { o.put("min", it.first.toString()).put("max", it.last.toString()) } }
                        .put("writable", true)
                }
                is SettingsItem.TimeRange -> i.value().let { v ->
                    o.put("kind", "time-range").put("value", v).put("shown", i.shown(v)).put("writable", true)
                }
                is SettingsItem.Choice -> o.put("kind", "choice").put("value", i.value()).put("shown", SettingsChange.shown(i))
                    .put("options", JSONArray(i.options().map { (id, name) -> JSONArray(listOf(id, name)) }))
                    .put("writable", !i.perPanel)
                    .also { if (i.perPanel) it.put("copy", false).put("local_only", true).put("reason_code", "per_panel_protected") }
                is SettingsItem.Text -> {
                    val v = i.value().let { if (redactValues) Redact.text(it, keepAdbKeys = false) else it }
                    // Its hint is for typing one, not a value to show beside another's.
                    val sh = (if (v.isBlank()) i.shown(v).ifBlank { manageText("manage.panels.none") } else SettingsChange.shown(i)).let { if (redactValues) Redact.text(it, keepAdbKeys = false) else it }
                    val adminOnly = redactValues && isTrustedHttpHosts(i, key)
                    o.put("kind", "text").put("value", v).put("shown", sh)
                        .put("restarts", i.restartsApp)
                        .put("writable", !i.perPanel && !adminOnly)
                        .also { if (i.perPanel) it.put("copy", false).put("local_only", true).put("reason_code", "per_panel_protected") }
                        .also { if (adminOnly) it.put("reason_code", "ha_admin_required") }
                }
                // The panel's PIN is only its own: not in the API, so not in Copy settings or a backup either.
                is SettingsItem.SignIn -> if (i.digits != null) return@runCatching null else o.put("kind", "sign-in")
                    .put("set", i.isSet())
                    .put("writable", false)
                    .put("write_only", true)
                    .put("local_only", true)
                    .put("reason_code", "write_only_credential")
                else -> return@runCatching null
            }
        }.getOrNull()

        /** The question the panel asks before setting [item] to [raw], or null when it asks none. */
        fun question(item: SettingsItem, raw: String): SettingsItem.Confirm? = when {
            item is SettingsItem.Switch && (raw == "on" || raw == "off") -> runCatching { item.confirm(raw == "on") }.getOrNull()
            item is SettingsItem.Action && raw == SettingsItem.Action.RUN -> item.confirm
            item is SettingsItem.Text -> runCatching { item.confirm(raw) }.getOrNull()
            // A choice that asks first (the radio's role).
            item is SettingsItem.Choice -> runCatching { item.confirm(raw) }.getOrNull()
            else -> null
        }

        /** "Screen › Turn off when idle", for the Log. */
        fun what(section: SettingsSection, key: String) =
            "${section.title} › " + if (key == SettingsChange.MASTER) "on/off" else key.replace("/", " › ")

        /**
         * Where a request came from, for the Log: its page's address from `Origin`, else [stated], the address the page
         * gave itself (Safari sends `Origin: null` on the handoff's post from a new tab, #466 panel run), else "no page".
         */
        fun from(req: HttpRequest, stated: String? = null): String =
            host(req.headers["origin"]?.takeIf { "://" in it }?.substringAfter("://")) ?: host(stated) ?: "no page"

        /** Only the characters an address has, at most 80. */
        private fun host(s: String?): String? = s?.filter { it.isLetterOrDigit() || it in ".:-[]" }?.take(80)?.ifEmpty { null }
    }
}
