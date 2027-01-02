/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.net.HttpClient
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.security.GeneralSecurityException
import java.util.Arrays

/**
 * Pure-JVM Home Assistant HTTP + WebSocket client for creating a dedicated non-administrator
 * wall-panel user, signing in as that user with PKCE S256, verifying the resulting user, and
 * revoking + proving gone the administrator's sign-in.
 *
 * Checked against Home Assistant 2026.11, 2026.12, and 2027.1.0b0.
 * Never logs passwords, refresh tokens, access tokens, auth codes, or PKCE verifiers.
 */
class PanelAccountClient(
    private val http: HttpPoster = UrlConnectionPoster(),
    private val jsonHttp: JsonHttp = HttpClientJsonHttp(),
    private val connectWs: (String) -> HaSocket = { WsHaSocket.connect(it, connectTimeoutMs = 4_000, readTimeoutMs = 8_000) },
) {
    /** Minimal JSON HTTP transport for `/auth/login_flow`; injectable for fakes and fault injection. */
    interface JsonHttp {
        fun postJson(url: String, body: JSONObject): Pair<Int, String>
        fun delete(url: String): Pair<Int, String>
    }

    /** Default [JsonHttp] over Glassworks' [HttpClient] (Happy Eyeballs, bounded timeouts, no redirects). */
    class HttpClientJsonHttp(
        private val client: HttpClient = HttpClient(connectTimeoutMs = 5_000, readTimeoutMs = 10_000),
    ) : JsonHttp {
        override fun postJson(url: String, body: JSONObject): Pair<Int, String> = call {
            client.request(
                method = "POST",
                url = url,
                headers = mapOf("content-type" to "application/json", "accept" to "application/json"),
                body = body.toString().toByteArray(Charsets.UTF_8),
                maxBytes = 256 * 1024,
            )
        }

        override fun delete(url: String): Pair<Int, String> = call {
            client.request(
                method = "DELETE",
                url = url,
                headers = mapOf("accept" to "application/json"),
                maxBytes = 64 * 1024,
            )
        }

        private fun call(block: () -> HttpClient.Response): Pair<Int, String> = try {
            block().let { it.status to it.body.toString(Charsets.UTF_8) }
        } catch (e: IOException) {
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    private val tokens = HaTokenClient(http)

    /** Result of `GET /auth/providers`. */
    sealed interface ProvidersResult {
        data class HasHomeAssistant(val providerId: String?) : ProvidersResult
        data object NoHomeAssistant : ProvidersResult
        data class Error(val reason: String) : ProvidersResult
    }

    /** Snapshot of one HA user from `config/auth/list`. */
    data class UserRecord(
        val id: String,
        val name: String,
        val username: String?,
        val isOwner: Boolean,
        val groupIds: List<String>,
        val credentialsCount: Int,
    ) {
        val isAdmin: Boolean get() = GROUP_ADMIN in groupIds
    }

    /** Result of probing eligibility and dashboard visibility over the admin's WebSocket. */
    sealed interface ProbeResult {
        data class Eligible(
            val adminOnlyDashboard: Boolean,
            val dashboardTitle: String?,
        ) : ProbeResult
        data object NotAdmin : ProbeResult
        data object NoProvider : ProbeResult
        data class Failed(val reason: String) : ProbeResult
    }

    /** Result of `config/auth/create`. */
    sealed interface CreateUserResult {
        data class Created(val user: UserRecord) : CreateUserResult
        /** Failed before the create command was sent; nothing was created on HA. */
        data class NotSent(val reason: String) : CreateUserResult
        data class Refused(val code: String, val message: String) : CreateUserResult
        /** Connection dropped or reply missing after sending request; HA may have created the user. */
        data class AnswerLost(val reason: String) : CreateUserResult
    }

    /** Result of `config/auth_provider/homeassistant/create`. */
    sealed interface CreateLoginResult {
        data object Created : CreateLoginResult
        /** Failed before the create command was sent; no login was created on HA. */
        data class NotSent(val reason: String) : CreateLoginResult
        data class Refused(val code: String, val message: String) : CreateLoginResult
        /** Connection dropped or reply missing after sending request; HA may have created the login. */
        data class AnswerLost(val reason: String) : CreateLoginResult
    }

    /** Result of deleting a user or credential. */
    sealed interface DeleteResult {
        data object Deleted : DeleteResult
        data object NotFound : DeleteResult
        data class Failed(val reason: String) : DeleteResult
    }

    /** Result of `/auth/login_flow` + `/auth/token` for the newly created user. */
    sealed interface LoginResult {
        data class Ok(val auth: StoredAuth, val first: TokenResult.Ok) : LoginResult
        data class Failed(val reason: String) : LoginResult
    }

    /** Result of verifying the new account via `auth/current_user` over its own access token. */
    sealed interface VerifyResult {
        data class Verified(val userId: String, val name: String) : VerifyResult
        /**
         * Signed in, but either the user id didn't match or HA reported `is_admin=true` / `is_owner=true`
         * (for example, an orphaned login causes HA to auto-create an administrator account).
         * [actualUserId] is reported so cleanup can delete the unexpected user too.
         */
        data class UnexpectedUser(val actualUserId: String?, val isAdmin: Boolean, val isOwner: Boolean) : VerifyResult
        data class Failed(val reason: String) : VerifyResult
    }

    /** Result of revoking an admin refresh token and proving it returns `400 invalid_grant`. */
    sealed interface RevokeProof {
        data object ConfirmedInvalidGrant : RevokeProof
        data class NotConfirmed(val reason: String) : RevokeProof
    }

    /** Result of checking whether a previously revoked token is still rejected with `400 invalid_grant`. */
    sealed interface ProofCheck {
        data object StillInvalidGrant : ProofCheck
        /** HA accepted the refresh token again (e.g. power cut before HA flushed auth storage). */
        data object StillValid : ProofCheck
        data class Inconclusive(val reason: String) : ProofCheck
    }

    /** Checks `GET /auth/providers` (unauthenticated) for the `"homeassistant"` provider. */
    fun checkProviders(haBase: String): ProvidersResult {
        val (status, body) = http.get(OAuth.trimBase(haBase) + "/auth/providers", maxBytes = 64 * 1024)
        if (status !in 200..299) return ProvidersResult.Error("providers_http_$status")
        val arr = try {
            JSONObject(body).optJSONArray("providers")
                ?: return ProvidersResult.Error("providers_invalid_json")
        } catch (_: JSONException) {
            return ProvidersResult.Error("providers_invalid_json")
        }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("type") == PROVIDER_HOMEASSISTANT) {
                val id = if (item.isNull("id")) null else item.optString("id").ifEmpty { null }
                return ProvidersResult.HasHomeAssistant(id)
            }
        }
        return ProvidersResult.NoHomeAssistant
    }

    /**
     * Checks `/auth/providers`, verifies the current sign-in is an administrator (`auth/current_user`),
     * and checks whether the chosen dashboard (explicit [urlSetting] or HA's default dashboard) has `require_admin`.
     */
    fun probe(haBase: String, accessToken: String, urlSetting: String = "auto"): ProbeResult {
        when (val p = checkProviders(haBase)) {
            is ProvidersResult.HasHomeAssistant -> Unit
            ProvidersResult.NoHomeAssistant -> return ProbeResult.NoProvider
            is ProvidersResult.Error -> return ProbeResult.Failed(p.reason)
        }
        val first = withAdminWs(haBase, accessToken, onConnectFail = { ProbeResult.Failed(it) }) { ws ->
            val user = ws.ask(JSONObject().put("type", "auth/current_user"))
            val userObj = (user as? WsReply.Ok)?.result as? JSONObject
                ?: return@withAdminWs ProbeResult.Failed("current_user_failed")
            if (!userObj.optBoolean("is_admin", false)) return@withAdminWs ProbeResult.NotAdmin
            if (userObj.optString("id").isEmpty()) return@withAdminWs ProbeResult.Failed("missing_user_id")
            val dash = checkAdminOnlyDashboard(ws, urlSetting) ?: return@withAdminWs null
            ProbeResult.Eligible(dash.first, dash.second)
        }
        if (first != null) return first
        // Dashboard lookup failed after current_user succeeded: try once more; if it still fails,
        // treat the whole probe as unanswered so we never hide an admin-only dashboard warning.
        return withAdminWs(haBase, accessToken, onConnectFail = { ProbeResult.Failed(it) }) { ws ->
            val dash = checkAdminOnlyDashboard(ws, urlSetting)
                ?: return@withAdminWs ProbeResult.Failed("dashboard_lookup_failed")
            ProbeResult.Eligible(dash.first, dash.second)
        }
    }

    /** Lists all users via `config/auth/list`. Null if unreachable or refused. */
    fun listUsers(haBase: String, accessToken: String): List<UserRecord>? =
        withAdminWs(haBase, accessToken, onConnectFail = { null }) { ws ->
            listUsers(ws)
        }

    /** Creates a non-admin user in the fixed [GROUP_USERS] (`system-users`) group. */
    fun createUser(haBase: String, accessToken: String, displayName: String): CreateUserResult =
        withAdminWs(
            haBase,
            accessToken,
            onConnectFail = { CreateUserResult.NotSent(it) },
            onBlockFail = { CreateUserResult.AnswerLost(it) },
        ) { ws ->
            val req = JSONObject()
                .put("type", "config/auth/create")
                .put("name", displayName)
                .put("group_ids", JSONArray().put(GROUP_USERS))
                .put("local_only", false)
            when (val r = ws.ask(req)) {
                is WsReply.Lost -> CreateUserResult.AnswerLost(r.reason)
                is WsReply.Err -> CreateUserResult.Refused(r.code, r.message)
                is WsReply.Ok -> {
                    val userObj = (r.result as? JSONObject)?.optJSONObject("user")
                        ?: return@withAdminWs CreateUserResult.AnswerLost("missing_user")
                    val parsed = parseUser(userObj)
                        ?: return@withAdminWs CreateUserResult.AnswerLost("malformed_user")
                    CreateUserResult.Created(parsed)
                }
            }
        }

    /**
     * Attaches a Home Assistant username + password login to [userId].
     * Caller owns [password] and must zero it in `finally`.
     */
    fun createLogin(haBase: String, accessToken: String, userId: String, username: String, password: CharArray): CreateLoginResult =
        withAdminWs(
            haBase,
            accessToken,
            onConnectFail = { CreateLoginResult.NotSent(it) },
            onBlockFail = { CreateLoginResult.AnswerLost(it) },
        ) { ws ->
            val req = JSONObject()
                .put("type", "config/auth_provider/homeassistant/create")
                .put("user_id", userId)
                .put("username", username)
                .put("password", String(password))
            when (val r = ws.ask(req)) {
                is WsReply.Lost -> CreateLoginResult.AnswerLost(r.reason)
                is WsReply.Ok -> CreateLoginResult.Created
                is WsReply.Err -> CreateLoginResult.Refused(r.code, r.message)
            }
        }

    /** Deletes a user via `config/auth/delete`. Also removes attached credentials on HA. */
    fun deleteUser(haBase: String, accessToken: String, userId: String): DeleteResult =
        withAdminWs(haBase, accessToken, onConnectFail = { DeleteResult.Failed(it) }) { ws ->
            val req = JSONObject().put("type", "config/auth/delete").put("user_id", userId)
            when (val r = ws.ask(req)) {
                is WsReply.Ok -> DeleteResult.Deleted
                is WsReply.Err -> if (r.code == "not_found") DeleteResult.NotFound else DeleteResult.Failed(r.code)
                is WsReply.Lost -> DeleteResult.Failed(r.reason)
            }
        }

    /**
     * Deletes an orphaned Home Assistant provider login via `config/auth_provider/homeassistant/delete`.
     * Caller MUST ONLY invoke this for a username whose creation this attempt initiated and succeeded or lost answer;
     * NEVER after a refused/already-exists error (which may belong to another user).
     */
    fun deleteLogin(haBase: String, accessToken: String, username: String): DeleteResult =
        withAdminWs(haBase, accessToken, onConnectFail = { DeleteResult.Failed(it) }) { ws ->
            val req = JSONObject().put("type", "config/auth_provider/homeassistant/delete").put("username", username)
            when (val r = ws.ask(req)) {
                is WsReply.Ok -> DeleteResult.Deleted
                is WsReply.Err -> {
                    val lower = r.message.lowercase()
                    if (r.code == "not_found" || (r.code == "home_assistant_error" && NOT_FOUND_RE.containsMatchIn(lower))) {
                        DeleteResult.NotFound
                    } else {
                        DeleteResult.Failed(r.code)
                    }
                }
                is WsReply.Lost -> DeleteResult.Failed(r.reason)
            }
        }

    /**
     * Signs in once via `/auth/login_flow` (PKCE S256) and exchanges the auth code at `/auth/token`.
     * Always `DELETE`s an unfinished login flow on error. Never retries inside this method (IP-ban protection).
     */
    fun loginWithPassword(
        haBase: String,
        clientId: String,
        providerId: String?,
        username: String,
        password: CharArray,
    ): LoginResult {
        val base = OAuth.trimBase(haBase)
        val redirectUri = OAuth.trimBase(clientId) + "/callback"
        val verifier = OAuth.newCodeVerifier()
        val challenge = OAuth.codeChallenge(verifier)
        val handler = JSONArray().put(PROVIDER_HOMEASSISTANT).put(providerId ?: JSONObject.NULL)
        val startBody = JSONObject()
            .put("client_id", clientId)
            .put("handler", handler)
            .put("redirect_uri", redirectUri)
            .put("code_challenge", challenge)
            .put("code_challenge_method", "S256")
        val (startStatus, startRaw) = jsonHttp.postJson("$base/auth/login_flow", startBody)
        if (startStatus !in 200..299) return LoginResult.Failed("login_flow_start_http_$startStatus")
        val startJson = try { JSONObject(startRaw) } catch (_: JSONException) { return LoginResult.Failed("login_flow_start_invalid_json") }
        val flowId = startJson.optString("flow_id").takeIf { it.isNotEmpty() && FLOW_ID.matches(it) }
            ?: return LoginResult.Failed("login_flow_missing_flow_id")
        if (startJson.optString("type") != "form") {
            runCatching { jsonHttp.delete("$base/auth/login_flow/$flowId") }
            return LoginResult.Failed("login_flow_unexpected_start")
        }

        var completed = false
        try {
            val submitBody = JSONObject()
                .put("client_id", clientId)
                .put("username", username)
                .put("password", String(password))
            val (subStatus, subRaw) = jsonHttp.postJson("$base/auth/login_flow/$flowId", submitBody)
            if (subStatus !in 200..299) return LoginResult.Failed("login_flow_submit_http_$subStatus")
            val subJson = try { JSONObject(subRaw) } catch (_: JSONException) { return LoginResult.Failed("login_flow_submit_invalid_json") }
            if (subJson.optString("type") != "create_entry") {
                return LoginResult.Failed("login_flow_incomplete_${subJson.optString("type")}")
            }
            completed = true
            val code = subJson.optString("result").takeIf { it.isNotEmpty() }
                ?: return LoginResult.Failed("login_flow_missing_code")
            return when (val r = tokens.exchangeCode(base, clientId, code, verifier)) {
                is TokenResult.Ok -> {
                    val rt = r.refreshToken ?: return LoginResult.Failed("token_exchange_missing_refresh")
                    LoginResult.Ok(StoredAuth(base, clientId, rt), r)
                }
                is TokenResult.Error -> LoginResult.Failed("token_exchange:" + r.code + ":" + r.httpStatus)
            }
        } finally {
            if (!completed) runCatching { jsonHttp.delete("$base/auth/login_flow/$flowId") }
        }
    }

    /**
     * Connects to HA's WebSocket using the new account's [accessToken] and verifies `auth/current_user`
     * matches [expectedUserId] and is neither an administrator nor owner.
     * Note: HA's `auth/current_user` returns `id`, `name`, `is_owner`, `is_admin`, `credentials`, `mfa_modules`
     * (no `is_active` field).
     */
    fun verifyNewUser(haBase: String, accessToken: String, expectedUserId: String): VerifyResult =
        withAdminWs(haBase, accessToken, onConnectFail = { VerifyResult.Failed(it) }) { ws ->
            val reply = ws.ask(JSONObject().put("type", "auth/current_user"))
            val obj = (reply as? WsReply.Ok)?.result as? JSONObject
                ?: return@withAdminWs VerifyResult.Failed("verify_current_user_failed")
            val actualId = obj.optString("id").ifEmpty { null }
            val isAdmin = obj.optBoolean("is_admin", true)
            val isOwner = obj.optBoolean("is_owner", true)
            if (actualId != expectedUserId || isAdmin || isOwner) {
                return@withAdminWs VerifyResult.UnexpectedUser(actualId, isAdmin, isOwner)
            }
            VerifyResult.Verified(actualId, obj.optString("name"))
        }

    /** Best-effort revoke without proof (e.g. cleaning up an unused new token after a verification/store failure). */
    fun revokeBestEffort(auth: StoredAuth): Boolean = tokens.revoke(auth)

    /**
     * Sends `POST /auth/revoke` for [oldAdmin], then calls `POST /auth/token` (`grant_type=refresh_token`)
     * ONCE to prove Home Assistant rejects it with `400 invalid_grant`.
     */
    fun revokeAndProveGone(oldAdmin: StoredAuth): RevokeProof {
        if (!tokens.revoke(oldAdmin)) return RevokeProof.NotConfirmed("revoke_failed")
        return when (val check = checkStillRevoked(oldAdmin)) {
            ProofCheck.StillInvalidGrant -> RevokeProof.ConfirmedInvalidGrant
            ProofCheck.StillValid -> RevokeProof.NotConfirmed("token_still_valid")
            is ProofCheck.Inconclusive -> RevokeProof.NotConfirmed(check.reason)
        }
    }

    /** Single `POST /auth/token` (`grant_type=refresh_token`) call for durability/power-cut checks. */
    fun refreshToken(auth: StoredAuth): TokenResult = tokens.refresh(auth)

    /**
     * Single `POST /auth/token` (`grant_type=refresh_token`) check used for both the initial proof
     * and the delayed (>= 5 s) durability confirmation.
     */
    fun checkStillRevoked(oldAdmin: StoredAuth): ProofCheck = when (val r = tokens.refresh(oldAdmin)) {
        is TokenResult.Error -> if (r.isRevoked) ProofCheck.StillInvalidGrant else ProofCheck.Inconclusive("${r.code} (${r.httpStatus})")
        is TokenResult.Ok -> ProofCheck.StillValid
    }

    // ---- Internal WebSocket helpers ----

    private fun checkAdminOnlyDashboard(ws: WsSession, urlSetting: String): Pair<Boolean, String?>? {
        val panels = (ws.ask(JSONObject().put("type", "get_panels")) as? WsReply.Ok)?.result as? JSONObject
            ?: return null
        val targetPath = resolveDashboardPath(ws, urlSetting, panels) ?: return null
        panels.optJSONObject(targetPath)?.let { p ->
            val reqAdmin = p.optBoolean("require_admin", false)
            val title = p.optString("title").trim().ifEmpty { null }
            return reqAdmin to title
        }
        val list = (ws.ask(JSONObject().put("type", "lovelace/dashboards/list")) as? WsReply.Ok)?.result as? JSONArray
            ?: return null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("url_path").trim().trim('/') == targetPath) {
                return item.optBoolean("require_admin", false) to item.optString("title").trim().ifEmpty { null }
            }
        }
        return false to null
    }

    private fun resolveDashboardPath(ws: WsSession, urlSetting: String, panels: JSONObject): String? {
        val trimmed = urlSetting.trim()
        val explicitSegment = if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) {
            ""
        } else {
            try {
                URI(trimmed).rawPath.orEmpty().trim('/').substringBefore('/')
            } catch (_: URISyntaxException) {
                ""
            } catch (_: IllegalArgumentException) {
                ""
            }
        }
        if (explicitSegment.isNotEmpty()) return explicitSegment
        // Default ("auto" or root "/"): resolve user core default_panel, then system core default_panel, then home/lovelace
        for (type in listOf("frontend/get_user_data", "frontend/get_system_data")) {
            val reply = ws.ask(JSONObject().put("type", type).put("key", "core"))
            if (reply is WsReply.Lost) return null
            val res = (reply as? WsReply.Ok)?.result as? JSONObject
            val panel = res?.optJSONObject("value")?.optString("default_panel")?.trim()?.takeIf { it.isNotEmpty() }
            if (panel != null && panels.has(panel)) return panel
        }
        return if (panels.has("home")) "home" else "lovelace"
    }

    private fun listUsers(ws: WsSession): List<UserRecord>? {
        val reply = ws.ask(JSONObject().put("type", "config/auth/list"))
        val arr = (reply as? WsReply.Ok)?.result as? JSONArray ?: return null
        val out = ArrayList<UserRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            parseUser(obj)?.let { out += it }
        }
        return out
    }

    private fun parseUser(obj: JSONObject): UserRecord? {
        val id = obj.optString("id").ifEmpty { return null }
        val name = obj.optString("name")
        val username = if (obj.isNull("username")) null else obj.optString("username").ifEmpty { null }
        val groupsArr = obj.optJSONArray("group_ids")
        val groups = if (groupsArr == null) emptyList() else List(groupsArr.length()) { groupsArr.optString(it) }.filter { it.isNotEmpty() }
        val credsArr = obj.optJSONArray("credentials")
        return UserRecord(
            id = id,
            name = name,
            username = username,
            isOwner = obj.optBoolean("is_owner", false),
            groupIds = groups,
            credentialsCount = credsArr?.length() ?: 0,
        )
    }

    private sealed interface WsReply {
        data class Ok(val result: Any?) : WsReply
        data class Err(val code: String, val message: String) : WsReply
        data class Lost(val reason: String) : WsReply
    }

    private class WsSession(private val socket: HaSocket) {
        private var seq = 0

        fun ask(msg: JSONObject): WsReply {
            val id = ++seq
            msg.put("id", id)
            try {
                socket.send(msg.toString())
            } catch (e: IOException) {
                return WsReply.Lost(e.message ?: "send_failed")
            }
            while (true) {
                val raw = try { socket.receive() } catch (e: IOException) { return WsReply.Lost(e.message ?: "receive_failed") }
                    ?: return WsReply.Lost("connection_closed")
                val json = try { JSONObject(raw) } catch (_: JSONException) { return WsReply.Lost("invalid_json") }
                if (json.optString("type") == "result" && json.optInt("id", -1) == id) {
                    return if (json.optBoolean("success", false)) {
                        WsReply.Ok(if (json.isNull("result")) null else json.opt("result"))
                    } else {
                        val err = json.optJSONObject("error")
                        WsReply.Err(err?.optString("code").orEmpty(), err?.optString("message").orEmpty())
                    }
                }
            }
        }
    }

    private fun <T> withAdminWs(
        haBase: String,
        accessToken: String,
        onConnectFail: (String) -> T,
        onBlockFail: (String) -> T = onConnectFail,
        block: (WsSession) -> T,
    ): T {
        val url = HaThreadClient.websocketUrl(haBase) ?: return onConnectFail("invalid_ws_url")
        val socket = try {
            connectWs(url)
        } catch (e: IOException) {
            return onConnectFail(e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            return onConnectFail(e.message ?: e.javaClass.simpleName)
        } catch (e: GeneralSecurityException) {
            return onConnectFail(e.message ?: e.javaClass.simpleName)
        }
        try {
            val authed = try {
                val helloRaw = socket.receive() ?: return onConnectFail("closed_before_auth_required")
                val hello = JSONObject(helloRaw)
                if (hello.optString("type") != "auth_required") return onConnectFail("unexpected_ws_greeting")
                socket.send(JSONObject().put("type", "auth").put("access_token", accessToken).toString())
                val authRaw = socket.receive() ?: return onConnectFail("closed_during_ws_auth")
                val auth = JSONObject(authRaw)
                auth.optString("type") == "auth_ok"
            } catch (e: IOException) {
                return onConnectFail(e.message ?: e.javaClass.simpleName)
            } catch (e: JSONException) {
                return onConnectFail(e.message ?: e.javaClass.simpleName)
            }
            if (!authed) return onConnectFail("ws_auth_rejected")
            return try {
                block(WsSession(socket))
            } catch (e: IOException) {
                onBlockFail(e.message ?: e.javaClass.simpleName)
            } catch (e: JSONException) {
                onBlockFail(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    companion object {
        /** Fixed non-administrator Home Assistant group id. Never configurable. */
        const val GROUP_USERS = "system-users"
        private const val GROUP_ADMIN = "system-admin"
        private const val PROVIDER_HOMEASSISTANT = "homeassistant"
        private val FLOW_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
        private val NOT_FOUND_RE = Regex("not\\s+found")

        /** Overwrites a password buffer in memory. */
        fun zero(chars: CharArray) {
            Arrays.fill(chars, '\u0000')
        }
    }
}
