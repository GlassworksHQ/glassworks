/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory Home Assistant server implementing the exact HTTP + WebSocket auth and user-management
 * behavior of Home Assistant 2026.11–2027.1, with per-step fault injection for every failure case.
 */
class FakeHaAccountServer(
    val base: String = "http://192.0.2.10:8123",
    val clientId: String = "http://192.0.2.20:8099/",
) {
    data class User(
        val id: String,
        val name: String,
        var groupIds: List<String>,
        val isOwner: Boolean = false,
        val isActive: Boolean = true,
        val localOnly: Boolean = false,
        val systemGenerated: Boolean = false,
    ) {
        val isAdmin: Boolean get() = "system-admin" in groupIds
    }

    data class Credential(val userId: String, val username: String, val password: String)
    data class RefreshToken(val token: String, val userId: String, val clientId: String, @Volatile var revoked: Boolean = false)
    data class AccessToken(val token: String, val refreshToken: String, val userId: String)
    data class LoginFlow(
        val flowId: String,
        val clientId: String,
        val redirectUri: String,
        val codeChallenge: String?,
        val codeChallengeMethod: String?,
        @Volatile var completed: Boolean = false,
        @Volatile var aborted: Boolean = false,
    )
    data class AuthCode(val code: String, val userId: String, val clientId: String, val codeChallenge: String?, @Volatile var used: Boolean = false)
    data class Panel(val urlPath: String, val title: String, val componentName: String = "lovelace", val requireAdmin: Boolean = false)

    val providers: MutableList<JSONObject> = CopyOnWriteArrayList(
        listOf(JSONObject().put("name", "Home Assistant Local").put("id", JSONObject.NULL).put("type", "homeassistant")),
    )
    val users: MutableMap<String, User> = ConcurrentHashMap()
    /** Lowercased username -> Credential (models HA's separate `auth_provider.homeassistant` storage file). */
    val credentials: MutableMap<String, Credential> = ConcurrentHashMap()
    val refreshTokens: MutableMap<String, RefreshToken> = ConcurrentHashMap()
    val accessTokens: MutableMap<String, AccessToken> = ConcurrentHashMap()
    val loginFlows: MutableMap<String, LoginFlow> = ConcurrentHashMap()
    val authCodes: MutableMap<String, AuthCode> = ConcurrentHashMap()
    val panels: MutableMap<String, Panel> = ConcurrentHashMap<String, Panel>().apply {
        put("home", Panel("home", "Home", "lovelace", requireAdmin = false))
        put("lovelace", Panel("lovelace", "Overview", "lovelace", requireAdmin = false))
    }
    var userDefaultPanel: String? = null
    var systemDefaultPanel: String? = null

    val wsCalls: MutableList<String> = Collections.synchronizedList(ArrayList())
    val httpCalls: MutableList<String> = Collections.synchronizedList(ArrayList())
    val deletedFlows: MutableList<String> = Collections.synchronizedList(ArrayList())

    // ---- Fault injection hooks ----
    var providersResponse: (() -> Pair<Int, String>)? = null
    var onConnectWs: (() -> Unit)? = null
    var onCreateUser: ((name: String, groupIds: List<String>, create: () -> User) -> WsOutcome)? = null
    var onCreateCredentials: ((userId: String, username: String, password: String, create: () -> Unit) -> WsOutcome)? = null
    var onDeleteUser: ((userId: String, delete: () -> Boolean) -> WsOutcome)? = null
    var onDeleteCredentials: ((username: String, delete: () -> Boolean) -> WsOutcome)? = null
    var onListUsers: ((list: () -> JSONArray) -> WsOutcome)? = null
    var onCurrentUser: ((user: User) -> JSONObject)? = null
    var onGetPanels: ((defaultPanels: () -> JSONObject) -> WsOutcome)? = null
    var onLoginFlowStart: ((body: JSONObject) -> Pair<Int, String>?)? = null
    var onLoginFlowSubmit: ((flowId: String, body: JSONObject) -> Pair<Int, String>?)? = null
    var onTokenExchange: ((form: Map<String, String>) -> Pair<Int, String>?)? = null
    var onRevoke: ((token: String, defaultRevoke: () -> Pair<Int, String>) -> Pair<Int, String>)? = null
    var onRefresh: ((token: String, defaultRefresh: () -> Pair<Int, String>) -> Pair<Int, String>)? = null

    sealed interface WsOutcome {
        data class Result(val value: Any?) : WsOutcome
        data class Error(val code: String, val message: String) : WsOutcome
        /** Simulates TCP disconnect / lost reply after optional server-side mutation. */
        data object DropConnection : WsOutcome
    }

    private val seq = AtomicInteger(100)
    private fun randomSecret(): String = UUID.randomUUID().toString()

    val adminUser: User
    val adminAuth: StoredAuth
    val adminAccessToken: String

    init {
        adminUser = addUser("admin-1", "Alex", listOf("system-admin"), isOwner = true, username = "alex", password = randomSecret())
        val (auth, access) = issueTokens(adminUser.id, clientId)
        adminAuth = auth
        adminAccessToken = access
    }

    fun addUser(
        id: String = "user-${seq.incrementAndGet()}",
        name: String,
        groupIds: List<String> = listOf("system-users"),
        isOwner: Boolean = false,
        isActive: Boolean = true,
        username: String? = null,
        password: String = randomSecret(),
    ): User {
        val u = User(id, name, groupIds, isOwner = isOwner, isActive = isActive)
        users[id] = u
        if (username != null) credentials[username.trim().lowercase()] = Credential(id, username.trim().lowercase(), password)
        return u
    }

    fun issueTokens(userId: String, cid: String = clientId): Pair<StoredAuth, String> {
        val rt = "rt-${seq.incrementAndGet()}-${userId}"
        val at = "at-${seq.incrementAndGet()}-${userId}"
        refreshTokens[rt] = RefreshToken(rt, userId, cid)
        accessTokens[at] = AccessToken(at, rt, userId)
        return StoredAuth(base, cid, rt) to at
    }

    fun activeAccessTokenFor(refreshToken: String): String? {
        val rt = refreshTokens[refreshToken] ?: return null
        if (rt.revoked) return null
        return accessTokens.values.lastOrNull { it.refreshToken == refreshToken }?.token
    }

    fun isRevoked(refreshToken: String): Boolean = refreshTokens[refreshToken]?.revoked == true

    /** Users other than the initial admin user. */
    fun createdUsers(): List<User> = users.values.filter { it.id != adminUser.id }

    fun createdCredentials(): List<Credential> = credentials.values.filter { it.userId != adminUser.id }

    val httpPoster: HttpPoster = object : HttpPoster {
        override fun get(url: String, maxBytes: Int): Pair<Int, String> {
            httpCalls += "GET $url"
            if (url == "$base/auth/providers") {
                providersResponse?.let { return it() }
                return 200 to JSONObject()
                    .put("providers", JSONArray(providers))
                    .put("preselect_remember_me", true)
                    .toString()
            }
            return 404 to """{"message":"not found"}"""
        }

        override fun postForm(url: String, body: String): Pair<Int, String> {
            httpCalls += "POST $url"
            val form = OAuth.parseQuery(body)
            return when (url) {
                "$base/auth/token" -> handleToken(form)
                "$base/auth/revoke" -> handleRevoke(form)
                else -> 404 to """{"error":"not_found"}"""
            }
        }
    }

    val jsonHttp: PanelAccountClient.JsonHttp = object : PanelAccountClient.JsonHttp {
        override fun postJson(url: String, body: JSONObject): Pair<Int, String> {
            httpCalls += "POST_JSON $url"
            if (url == "$base/auth/login_flow") return handleLoginFlowStart(body)
            val prefix = "$base/auth/login_flow/"
            if (url.startsWith(prefix)) return handleLoginFlowSubmit(url.removePrefix(prefix), body)
            return 404 to """{"message":"not found"}"""
        }

        override fun delete(url: String): Pair<Int, String> {
            httpCalls += "DELETE $url"
            val prefix = "$base/auth/login_flow/"
            if (url.startsWith(prefix)) {
                val id = url.removePrefix(prefix)
                deletedFlows += id
                loginFlows[id]?.aborted = true
                return 200 to "{}"
            }
            return 404 to "{}"
        }
    }

    fun connectWs(url: String): HaSocket {
        onConnectWs?.invoke()
        val expected = HaThreadClient.websocketUrl(base)
        if (url != expected) throw IOException("wrong websocket url: $url (expected $expected)")
        return FakeSocket()
    }

    fun client(): PanelAccountClient = PanelAccountClient(httpPoster, jsonHttp, ::connectWs)

    private fun handleLoginFlowStart(body: JSONObject): Pair<Int, String> {
        onLoginFlowStart?.invoke(body)?.let { return it }
        val cid = body.optString("client_id")
        val redir = body.optString("redirect_uri")
        val handler = body.optJSONArray("handler")
        if (cid.isEmpty() || !FrontendUrls.sameOrigin(cid, redir)) {
            return 400 to """{"message":"Invalid redirect_uri"}"""
        }
        if (handler == null || handler.length() < 2 || handler.optString(0) != "homeassistant") {
            return 400 to """{"message":"Invalid handler"}"""
        }
        val providerId = if (handler.isNull(1)) null else handler.optString(1)
        val hasProvider = providers.any {
            it.optString("type") == "homeassistant" &&
                (if (it.isNull("id")) null else it.optString("id")) == providerId
        }
        if (!hasProvider) return 400 to """{"message":"Unknown handler"}"""
        val id = "flow-${seq.incrementAndGet()}"
        val cc = body.optString("code_challenge").ifEmpty { null }
        val ccm = body.optString("code_challenge_method").ifEmpty { null }
        if (cc != null && ccm != "S256") return 400 to """{"message":"Invalid code_challenge_method"}"""
        loginFlows[id] = LoginFlow(id, cid, redir, cc, ccm)
        return 200 to JSONObject()
            .put("type", "form")
            .put("flow_id", id)
            .put("handler", handler)
            .put("step_id", "init")
            .put("errors", JSONObject.NULL)
            .toString()
    }

    private fun handleLoginFlowSubmit(flowId: String, body: JSONObject): Pair<Int, String> {
        onLoginFlowSubmit?.invoke(flowId, body)?.let { return it }
        val flow = loginFlows[flowId] ?: return 404 to """{"message":"Invalid flow"}"""
        if (flow.aborted || flow.completed) return 404 to """{"message":"Flow ended"}"""
        if (body.optString("client_id") != flow.clientId) return 400 to """{"message":"Client id mismatch"}"""
        val username = body.optString("username").trim().lowercase()
        val password = body.optString("password")
        val cred = credentials[username]
        val user = cred?.let { users[it.userId] }
        if (cred == null || user == null || !user.isActive || cred.password != password) {
            return 200 to JSONObject()
                .put("type", "form")
                .put("flow_id", flowId)
                .put("step_id", "init")
                .put("errors", JSONObject().put("base", "invalid_auth"))
                .toString()
        }
        flow.completed = true
        val code = "code-${seq.incrementAndGet()}"
        authCodes[code] = AuthCode(code, user.id, flow.clientId, flow.codeChallenge)
        return 200 to JSONObject()
            .put("type", "create_entry")
            .put("flow_id", flowId)
            .put("result", code)
            .toString()
    }

    private fun handleToken(form: Map<String, String>): Pair<Int, String> {
        onTokenExchange?.invoke(form)?.let { return it }
        return when (form["grant_type"]) {
            "authorization_code" -> {
                val code = form["code"].orEmpty()
                val cid = form["client_id"].orEmpty()
                val verifier = form["code_verifier"].orEmpty()
                val ac = authCodes[code]
                if (ac == null || ac.used || ac.clientId != cid) {
                    return 400 to """{"error":"invalid_request","error_description":"Invalid code"}"""
                }
                if (ac.codeChallenge != null) {
                    val expected = Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
                    if (expected != ac.codeChallenge) {
                        return 400 to """{"error":"invalid_request","error_description":"Invalid code verifier"}"""
                    }
                }
                ac.used = true
                val (auth, at) = issueTokens(ac.userId, cid)
                200 to JSONObject()
                    .put("access_token", at)
                    .put("expires_in", 1800)
                    .put("refresh_token", auth.refreshToken)
                    .put("token_type", "Bearer")
                    .put("ha_auth_provider", "homeassistant")
                    .toString()
            }
            "refresh_token" -> {
                val rtStr = form["refresh_token"].orEmpty()
                val cid = form["client_id"].orEmpty()
                val defaultRefresh = {
                    val rt = refreshTokens[rtStr]
                    when {
                        rt == null || rt.revoked -> 400 to """{"error":"invalid_grant","error_description":"Invalid refresh token"}"""
                        rt.clientId != cid -> 400 to """{"error":"invalid_request","error_description":"Invalid client_id"}"""
                        else -> {
                            val at = "at-${seq.incrementAndGet()}-${rt.userId}"
                            accessTokens[at] = AccessToken(at, rtStr, rt.userId)
                            200 to JSONObject().put("access_token", at).put("expires_in", 1800).put("token_type", "Bearer").toString()
                        }
                    }
                }
                onRefresh?.invoke(rtStr, defaultRefresh) ?: defaultRefresh()
            }
            else -> 400 to """{"error":"unsupported_grant_type"}"""
        }
    }

    private fun handleRevoke(form: Map<String, String>): Pair<Int, String> {
        val tok = form["token"].orEmpty()
        val defaultRevoke = {
            refreshTokens[tok]?.revoked = true
            // HA always returns 200 even if token is unknown.
            200 to ""
        }
        return onRevoke?.invoke(tok, defaultRevoke) ?: defaultRevoke()
    }

    private inner class FakeSocket : HaSocket {
        private val incoming = LinkedBlockingQueue<String>()
        private var closed = false
        private var authedUser: User? = null

        init {
            incoming += JSONObject().put("type", "auth_required").put("ha_version", "2026.12.0").toString()
        }

        override val isClosed: Boolean get() = closed

        override fun send(text: String) {
            if (closed) throw IOException("socket closed")
            val msg = JSONObject(text)
            val type = msg.optString("type")
            if (type == "auth") {
                val at = accessTokens[msg.optString("access_token")]
                val rt = at?.let { refreshTokens[it.refreshToken] }
                val user = at?.let { users[it.userId] }
                if (at == null || rt == null || rt.revoked || user == null || !user.isActive) {
                    incoming += JSONObject().put("type", "auth_invalid").put("message", "Invalid access token").toString()
                    closed = true
                } else {
                    authedUser = user
                    incoming += JSONObject().put("type", "auth_ok").put("ha_version", "2026.12.0").toString()
                }
                return
            }
            val user = authedUser ?: throw IOException("not authenticated")
            val id = msg.getInt("id")
            wsCalls += type
            val outcome = dispatchWs(user, type, msg)
            when (outcome) {
                WsOutcome.DropConnection -> closed = true
                is WsOutcome.Result -> incoming += JSONObject()
                    .put("id", id).put("type", "result").put("success", true)
                    .put("result", outcome.value ?: JSONObject.NULL)
                    .toString()
                is WsOutcome.Error -> incoming += JSONObject()
                    .put("id", id).put("type", "result").put("success", false)
                    .put("error", JSONObject().put("code", outcome.code).put("message", outcome.message))
                    .toString()
            }
        }

        override fun receive(): String? {
            if (incoming.isEmpty() && closed) return null
            return incoming.poll()
        }

        override fun close() {
            closed = true
        }
    }

    private fun dispatchWs(user: User, type: String, msg: JSONObject): WsOutcome {
        return when (type) {
            "auth/current_user" -> {
                // Live HA 2026.11–2027.1 returns id, name, is_owner, is_admin, credentials, mfa_modules (no is_active).
                val obj = onCurrentUser?.invoke(user) ?: JSONObject()
                    .put("id", user.id)
                    .put("name", user.name)
                    .put("is_owner", user.isOwner)
                    .put("is_admin", user.isAdmin)
                    .put("credentials", credentialsJson(user.id))
                    .put("mfa_modules", JSONArray())
                WsOutcome.Result(obj)
            }
            "get_panels" -> {
                val defaultPanels = {
                    JSONObject().apply {
                        for ((path, p) in panels) {
                            if (!user.isAdmin && p.requireAdmin) continue
                            put(path, JSONObject()
                                .put("component_name", p.componentName)
                                .put("title", p.title)
                                .put("url_path", p.urlPath)
                                .put("require_admin", p.requireAdmin))
                        }
                    }
                }
                onGetPanels?.invoke(defaultPanels) ?: WsOutcome.Result(defaultPanels())
            }
            "lovelace/dashboards/list" -> {
                val arr = JSONArray()
                for (p in panels.values) {
                    if (p.componentName != "lovelace" || p.urlPath == "home") continue
                    arr.put(JSONObject().put("url_path", p.urlPath).put("title", p.title).put("require_admin", p.requireAdmin))
                }
                WsOutcome.Result(arr)
            }
            "frontend/get_user_data" -> {
                val key = msg.optString("key")
                val value = if (key == "core" && userDefaultPanel != null) JSONObject().put("default_panel", userDefaultPanel) else JSONObject.NULL
                WsOutcome.Result(JSONObject().put("value", value))
            }
            "frontend/get_system_data" -> {
                val key = msg.optString("key")
                val value = if (key == "core" && systemDefaultPanel != null) JSONObject().put("default_panel", systemDefaultPanel) else JSONObject.NULL
                WsOutcome.Result(JSONObject().put("value", value))
            }
            "config/auth/list" -> {
                if (!user.isAdmin) return WsOutcome.Error("unauthorized", "Unauthorized")
                val defaultList = {
                    JSONArray().apply {
                        for (u in users.values) put(userJson(u))
                    }
                }
                onListUsers?.invoke(defaultList) ?: WsOutcome.Result(defaultList())
            }
            "config/auth/create" -> {
                if (!user.isAdmin) return WsOutcome.Error("unauthorized", "Unauthorized")
                val name = msg.optString("name")
                val groupsArr = msg.optJSONArray("group_ids") ?: JSONArray()
                val groups = List(groupsArr.length()) { groupsArr.getString(it) }
                val localOnly = msg.optBoolean("local_only", false)
                val doCreate = {
                    val created = User("user-${seq.incrementAndGet()}", name, groups, isOwner = false, isActive = true, localOnly = localOnly)
                    users[created.id] = created
                    created
                }
                onCreateUser?.invoke(name, groups, doCreate) ?: WsOutcome.Result(JSONObject().put("user", userJson(doCreate())))
            }
            "config/auth/delete" -> {
                if (!user.isAdmin) return WsOutcome.Error("unauthorized", "Unauthorized")
                val uid = msg.optString("user_id")
                val doDelete = {
                    val removed = users.remove(uid) != null
                    if (removed) {
                        credentials.entries.removeAll { it.value.userId == uid }
                        refreshTokens.values.filter { it.userId == uid }.forEach { it.revoked = true }
                    }
                    removed
                }
                onDeleteUser?.invoke(uid, doDelete) ?: if (doDelete()) WsOutcome.Result(null) else WsOutcome.Error("not_found", "User not found")
            }
            "config/auth_provider/homeassistant/create" -> {
                if (!user.isAdmin) return WsOutcome.Error("unauthorized", "Unauthorized")
                val uid = msg.optString("user_id")
                val username = msg.optString("username").trim().lowercase()
                val password = msg.optString("password")
                val doCreate = {
                    credentials[username] = Credential(uid, username, password)
                }
                onCreateCredentials?.invoke(uid, username, password, doCreate) ?: run {
                    when {
                        uid !in users -> WsOutcome.Error("not_found", "User not found")
                        username in credentials -> WsOutcome.Error("home_assistant_error", "Username \"$username\" already exists")
                        username.isEmpty() || password.isEmpty() -> WsOutcome.Error("invalid_format", "Invalid username or password")
                        else -> { doCreate(); WsOutcome.Result(null) }
                    }
                }
            }
            "config/auth_provider/homeassistant/delete" -> {
                if (!user.isAdmin) return WsOutcome.Error("unauthorized", "Unauthorized")
                val username = msg.optString("username").trim().lowercase()
                val doDelete = { credentials.remove(username) != null }
                onDeleteCredentials?.invoke(username, doDelete) ?: if (doDelete()) WsOutcome.Result(null) else WsOutcome.Error("home_assistant_error", "User not found")
            }
            else -> WsOutcome.Error("unknown_command", "Unknown command $type")
        }
    }

    private fun credentialsJson(userId: String): JSONArray = JSONArray().apply {
        for (c in credentials.values) {
            if (c.userId == userId) put(JSONObject().put("type", "homeassistant"))
        }
    }

    fun userJson(u: User): JSONObject {
        val uname = credentials.values.firstOrNull { it.userId == u.id }?.username
        return JSONObject()
            .put("id", u.id)
            .put("username", uname ?: JSONObject.NULL)
            .put("name", u.name)
            .put("is_owner", u.isOwner)
            .put("is_active", u.isActive)
            .put("local_only", u.localOnly)
            .put("system_generated", u.systemGenerated)
            .put("group_ids", JSONArray(u.groupIds))
            .put("credentials", credentialsJson(u.id))
    }
}
