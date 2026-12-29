/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The sign-in an MCP client finds by itself: OAuth 2.1 with PKCE, as the MCP authorization spec wants it, for the MCP
 * Server shard. The shard only points here (RFC 9728); who may connect, and to what, stays in Core.
 *
 * 1. The client reads [METADATA] (RFC 8414) and registers at [REGISTER] (RFC 7591).
 * 2. It opens [AUTHORIZE] in a browser. An administrator signs in to Manage with Home Assistant, sees who asks, ticks
 *    what it may do on [APPROVE], and the browser goes back with a one-time code.
 * 3. The client swaps the code at [TOKEN] for an access token and a refresh token of a [ManageClient] bound to the MCP
 *    service, which Security lists and revokes like any other. No Home Assistant token is ever given out.
 *
 * Registering needs no one's yes, so it stores nothing: the client ID holds the registration, signed ([OAuthKey]).
 */
class ManageOAuth(
    private val clients: ClientStore,
    private val key: OAuthKey,
    private val haBase: () -> String?,
    /** The MCP Server shard's port, while it runs and points clients here; else null. */
    private val mcpPort: () -> Int?,
    private val ownHosts: () -> Set<String>,
    /** A page that says why an app can't connect. */
    private val problem: (HttpRequest, String) -> HttpResponse,
    private val event: (String) -> Unit,
    private val monoMs: () -> Long,
    private val random: SecureRandom = SecureRandom(),
) {
    /** An app that may ask: registered here, or Home Assistant itself. */
    class App(val id: String, val name: String, val redirects: List<String>, val confidential: Boolean = false)

    /** What an app asked for, waiting for an administrator. */
    class Ask(
        val id: String, val app: App, val redirect: String, val state: String?, val challenge: String,
        val scopes: Set<ManageScope>, val issuer: String, val untilMs: Long,
    ) {
        /** Where the browser goes after the answer, for the person to recognize. */
        val goesTo: String get() = URI(redirect).let { u ->
            when {
                // An app's own scheme can put any host after it, so only the scheme says whose it is.
                u.scheme.lowercase().let { it != "http" && it != "https" } -> u.scheme
                u.host.lowercase() in LOOPBACK -> manageText("manage.oauth.here")
                else -> u.host
            }
        }
    }

    private class Code(val ask: Ask, val scopes: Set<ManageScope>, val by: String, val ha: String?, val untilMs: Long, var client: String? = null)

    private val asks = LinkedHashMap<String, Ask>()
    private val codes = LinkedHashMap<String, Code>()
    private val registering = PerAddress(20, WINDOW_MS)
    private val authorizing = PerAddress(30, WINDOW_MS)
    private val exchanging = PerAddress(60, WINDOW_MS)

    /** The answer to a client's own request, or null when [req] isn't one. No session and no cookie counts here. */
    fun handle(req: HttpRequest): HttpResponse? {
        if (req.path !in PUBLIC) return null
        if (req.method == "OPTIONS") return HttpResponse(204, CORS, ByteArray(0))
        val post = req.path == REGISTER || req.path == TOKEN
        if (if (post) req.method != "POST" else req.method != "GET" && req.method != "HEAD") return error(405, "invalid_request")
        val from = req.remote ?: "?"
        return when (req.path) {
            // Asked only of a client's own grant, so also while the shard is still starting.
            TOKEN -> if (exchanging.allow(from, monoMs())) token(req) else busy()
            METADATA -> if (mcpPort() == null) error(404, "not_found") else json(200, metadata(base(req)))
            REGISTER -> when {
                mcpPort() == null -> error(404, "not_found")
                !registering.allow(from, monoMs()) -> busy()
                else -> register(req)
            }
            else -> when {
                mcpPort() == null -> problem(req, manageText("manage.oauth.off"))
                !authorizing.allow(from, monoMs()) -> busy()
                else -> authorize(req)
            }
        }
    }

    /** This panel as the client reached it. The Host header names one of the panel's own addresses ([ManageServer.hostAllowed]). */
    private fun base(req: HttpRequest) = "http://" + req.headers["host"].orEmpty().trim().lowercase()

    private fun metadata(base: String) = JSONObject()
        .put("issuer", base)
        .put("authorization_endpoint", base + AUTHORIZE)
        .put("token_endpoint", base + TOKEN)
        .put("registration_endpoint", base + REGISTER)
        .put("response_types_supported", JSONArray(listOf("code")))
        .put("grant_types_supported", JSONArray(listOf("authorization_code", "refresh_token")))
        .put("code_challenge_methods_supported", JSONArray(listOf("S256")))
        .put("token_endpoint_auth_methods_supported", JSONArray(listOf("none", "client_secret_post")))
        .put("scopes_supported", JSONArray(ManageScope.entries.map { it.wire }))
        .put("authorization_response_iss_parameter_supported", true)

    // ------------------------------------------------------------------ registering

    private fun register(req: HttpRequest): HttpResponse {
        val o = runCatching { JSONObject(String(req.body, Charsets.UTF_8)) }.getOrNull() ?: return error(400, "invalid_client_metadata")
        val uris = o.optJSONArray("redirect_uris")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        if (uris.isEmpty() || uris.size > MAX_REDIRECTS || !uris.all(::redirectOk)) return error(400, "invalid_redirect_uri")
        val name = (if (o.isNull("client_name")) null else ClientStore.sanitizeName(o.optString("client_name").take(64))) ?: URI(uris.first()).let { it.host ?: it.scheme }.take(64)
        // The number keeps two computers with the same app apart: each is a client of its own on Security.
        val said = JSONObject().put("n", name).put("r", JSONArray(uris)).put("i", token().take(16)).toString()
        if (said.length > MAX_SAID) return error(400, "invalid_redirect_uri")
        val id = key.sign(said) ?: return error(500, "server_error")
        return json(201, JSONObject()
            .put("client_id", id).put("client_name", name).put("redirect_uris", JSONArray(uris))
            .put("grant_types", JSONArray(listOf("authorization_code", "refresh_token")))
            .put("response_types", JSONArray(listOf("code"))).put("token_endpoint_auth_method", "none"))
    }

    private fun app(id: String?): App? {
        if (id == HOME_ASSISTANT) return App(id, manageText("manage.oauth.ha.name"), listOfNotNull(MY_HOME_ASSISTANT, haBase()?.trim()?.trimEnd('/')?.let { it + HA_CALLBACK }), confidential = true)
        val said = key.read(id ?: return null) ?: return null
        return runCatching {
            val o = JSONObject(said)
            val r = o.getJSONArray("r")
            App(id, o.getString("n"), (0 until r.length()).map(r::getString))
        }.getOrNull()
    }

    /** What Home Assistant's own MCP integration asks for: it can't register, so its ID is fixed and its secret this panel's. */
    fun homeAssistantSecret(): String? = key.secret(HOME_ASSISTANT)

    // ------------------------------------------------------------------ asking

    private fun authorize(req: HttpRequest): HttpResponse {
        val q = req.query
        val app = app(q["client_id"]) ?: return problem(req, manageText("manage.oauth.unknown"))
        // Until the return address is known to be the app's, nothing is sent there, an error included.
        val redirect = q["redirect_uri"]?.takeIf { uri -> app.redirects.any { sameRedirect(it, uri) } } ?: return problem(req, manageText("manage.oauth.redirect"))
        val issuer = base(req)
        fun refuse(why: String) = HttpResponse.seeOther(back(redirect, q["state"], issuer, "error" to why))
        if (q["response_type"] != "code") return refuse("unsupported_response_type")
        val challenge = q["code_challenge"].orEmpty()
        if (q["code_challenge_method"] != "S256" || !CHALLENGE.matches(challenge)) return refuse("invalid_request")
        val resource = q["resource"]?.takeIf { it.isNotEmpty() }
        if (resource != null && !ours(resource)) return refuse("invalid_target")
        // Scopes this panel doesn't have are left out; what's granted is the administrator's choice anyway. An app that
        // names none, or none this panel knows, leaves all of it to them.
        val wanted = q["scope"].orEmpty().split(' ').mapNotNull(ManageScope::fromWire).toSet()
        val ask = Ask(token(), app, redirect, q["state"], challenge, wanted.ifEmpty { ManageScope.ALL }, issuer, monoMs() + ASK_MS)
        synchronized(asks) {
            asks.values.removeAll { it.untilMs <= monoMs() }
            while (asks.size >= MAX_WAITING) asks.remove(asks.keys.first())
            asks[ask.id] = ask
        }
        return HttpResponse.seeOther("$APPROVE?request=${ask.id}")
    }

    /** What waits under [id], or null when it ran out or was answered. */
    fun waiting(id: String?): Ask? = synchronized(asks) { asks[id ?: return null]?.takeIf { it.untilMs > monoMs() } }

    /** An administrator said yes to [scopes] of what [id] asks: where to send the browser. Null when it ran out meanwhile. */
    fun approve(id: String, scopes: Set<ManageScope>, by: String, ha: String?): String? {
        val ask = synchronized(asks) { waiting(id)?.also { asks.remove(id) } } ?: return null
        val granted = scopes intersect ask.scopes
        require(granted.isNotEmpty())
        val code = token()
        synchronized(codes) {
            codes.values.removeAll { it.untilMs <= monoMs() }
            while (codes.size >= MAX_WAITING) codes.remove(codes.keys.first())
            codes[SessionStore.hash(code)] = Code(ask, granted, by, ha, monoMs() + CODE_MS)
        }
        return back(ask.redirect, ask.state, ask.issuer, "code" to code)
    }

    fun deny(id: String): Pair<Ask, String>? {
        val ask = synchronized(asks) { waiting(id)?.also { asks.remove(id) } } ?: return null
        return ask to back(ask.redirect, ask.state, ask.issuer, "error" to "access_denied")
    }

    private fun back(redirect: String, state: String?, issuer: String, said: Pair<String, String>): String =
        redirect + (if ('?' in redirect) "&" else "?") + listOfNotNull(said, state?.let { "state" to it }, "iss" to issuer)
            .joinToString("&") { (k, v) -> k + "=" + HttpServer.enc(v) }

    /** Whether [resource] is this panel's MCP address (RFC 8707): a token is never made out for another server. */
    private fun ours(resource: String): Boolean {
        val u = runCatching { URI(resource) }.getOrNull() ?: return false
        return u.scheme == "http" && u.rawFragment == null && u.rawQuery == null && u.port == (mcpPort() ?: u.port) && u.path.orEmpty().trimEnd('/') == MCP_PATH && ManageServer.hostAllowed(u.rawAuthority, ownHosts())
    }

    // ------------------------------------------------------------------ tokens

    private fun token(req: HttpRequest): HttpResponse {
        val f = req.form
        val app = app(f["client_id"]) ?: return error(401, "invalid_client")
        if (app.confidential && !same(f["client_secret"], homeAssistantSecret())) return error(401, "invalid_client")
        f["resource"]?.takeIf { it.isNotEmpty() }?.let { if (!ours(it)) return error(400, "invalid_target") }
        return when (f["grant_type"]) {
            "authorization_code" -> exchange(app, f)
            "refresh_token" -> when (val r = clients.refresh(f["refresh_token"].orEmpty(), SessionStore.hash(app.id), haBase())) {
                is ClientStore.Refreshed.Ok -> granted(r.tokens)
                ClientStore.Refreshed.Refused -> error(400, "invalid_grant")
                ClientStore.Refreshed.Replayed -> {
                    logLine("A sign-in token of ${app.name} was used twice, so its access was revoked")
                    error(400, "invalid_grant")
                }
                ClientStore.Refreshed.NotSaved -> error(500, "server_error")
            }
            else -> error(400, "unsupported_grant_type")
        }
    }

    private fun exchange(app: App, f: Map<String, String>): HttpResponse {
        val hash = SessionStore.hash(f["code"].orEmpty())
        synchronized(codes) {
            val c = codes[hash]?.takeIf { it.untilMs > monoMs() && it.ask.app.id == app.id } ?: return error(400, "invalid_grant")
            c.client?.let { used ->
                // Someone else has the code too: neither keeps access (RFC 6749, 4.1.2).
                codes.remove(hash)
                clients.revoke(used)
                logLine("A sign-in code of ${app.name} was used twice, so its access was revoked")
                return error(400, "invalid_grant")
            }
            val fits = f["redirect_uri"] == c.ask.redirect && same(HaSignIn.challenge(f["code_verifier"].orEmpty()), c.ask.challenge) &&
                ClientStore.normalizeHa(c.ha) == ClientStore.normalizeHa(haBase())
            if (!fits) { codes.remove(hash); return error(400, "invalid_grant") }
            val t = clients.createOAuth(app.name, c.scopes, c.by, c.ha, ManageApi.MCP_SERVICE, SessionStore.hash(app.id)) ?: return error(500, "server_error")
            c.client = t.client.id
            logLine("${app.name} connected to the MCP server (${t.client.id}, approved by ${c.by}, scopes: ${words(c.scopes)})")
            return granted(t)
        }
    }

    private fun granted(t: ClientStore.OAuthTokens) = json(200, JSONObject()
        .put("access_token", t.access).put("token_type", "bearer").put("expires_in", ClientStore.ACCESS_TTL_MS / 1000)
        .put("refresh_token", t.refresh).put("scope", words(t.client.scopes)))

    /** A factory reset: nothing asked, no code and no registration outlives it. */
    fun clear() {
        synchronized(asks) { asks.clear() }
        synchronized(codes) { codes.clear() }
        key.renew()
    }

    /** A line for the Log: no token, code or address in it. */
    private fun logLine(line: String) = event(line)

    private fun words(scopes: Set<ManageScope>) = scopes.map { it.wire }.sorted().joinToString(" ")

    private fun token(): String = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private fun busy() = json(429, JSONObject().put("error", "temporarily_unavailable"), mapOf("Retry-After" to (WINDOW_MS / 1000).toString()))

    private fun error(status: Int, code: String) = json(status, JSONObject().put("error", code))

    private fun json(status: Int, o: JSONObject, extra: Map<String, String> = emptyMap()) = HttpResponse(status,
        mapOf("Content-Type" to "application/json;charset=utf-8", "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + CORS + extra,
        o.toString().toByteArray(Charsets.UTF_8))

    companion object {
        const val METADATA = "/.well-known/oauth-authorization-server"
        const val REGISTER = "/oauth/register"
        const val AUTHORIZE = "/oauth/authorize"
        const val TOKEN = "/oauth/token"

        /** The administrator's page, for a signed-in browser only. */
        const val APPROVE = "/oauth/approve"
        private val PUBLIC = setOf(METADATA, REGISTER, AUTHORIZE, TOKEN)

        /** The shard says with this diagnostics field that it points clients here; 1.0.0 doesn't. */
        const val SHARD_FIELD = "sign_in"
        const val SHARD_VALUE = "oauth"

        const val HOME_ASSISTANT = "home-assistant"
        const val MCP_PATH = "/mcp"
        private const val MY_HOME_ASSISTANT = "https://my.home-assistant.io/redirect/oauth"
        private const val HA_CALLBACK = "/auth/external/callback"

        private const val WINDOW_MS = 60_000L
        private const val ASK_MS = 10 * 60_000L

        /**
         * How long an app has to trade its code in: the longest RFC 6749 (4.1.2) advises. Home Assistant's comes back through
         * My Home Assistant, which first asks for Home Assistant's address and then whether to link the account.
         */
        private const val CODE_MS = 10 * 60_000L
        private const val MAX_WAITING = 64
        private const val MAX_REDIRECTS = 8
        private const val MAX_REDIRECT_CHARS = 400
        private const val MAX_SAID = 2000
        private val CHALLENGE = Regex("[A-Za-z0-9_-]{43}")
        private val APP_SCHEME = Regex("[a-z][a-z0-9+.-]{2,40}")
        private val LOOPBACK = setOf("127.0.0.1", "localhost", "[::1]")

        /** Schemes a browser runs or reads itself, so no app's. */
        private val NOT_AN_APP = setOf("javascript", "data", "file", "blob", "about", "vbscript", "intent", "content", "filesystem", "ftp", "view-source", "ws", "wss")

        /** Client pages of another origin (a browser-based MCP inspector) may read these answers; no cookie counts, so nothing leaks. */
        private val CORS = mapOf("Access-Control-Allow-Origin" to "*", "Access-Control-Allow-Methods" to listOf("GET", "POST", "OPTIONS").joinToString(),
            "Access-Control-Allow-Headers" to listOf("content-type", "authorization", "mcp-protocol-version").joinToString(), "Access-Control-Max-Age" to "600")

        /** Where a code may go: https, this computer over http, or an app's own scheme. */
        fun redirectOk(uri: String): Boolean {
            if (uri.length !in 1..MAX_REDIRECT_CHARS) return false
            val u = runCatching { URI(uri) }.getOrNull() ?: return false
            if (u.rawFragment != null || u.rawUserInfo != null) return false
            return when (val scheme = u.scheme?.lowercase()) {
                null -> false
                "https" -> !u.host.isNullOrEmpty()
                "http" -> u.host?.lowercase() in LOOPBACK
                else -> scheme !in NOT_AN_APP && APP_SCHEME.matches(scheme)
            }
        }

        /** Exactly the registered address, but any port on this computer: an app listens on whichever is free (RFC 8252, 7.3). */
        fun sameRedirect(registered: String, asked: String): Boolean {
            if (registered == asked) return true
            val r = runCatching { URI(registered) }.getOrNull() ?: return false
            val a = runCatching { URI(asked) }.getOrNull() ?: return false
            return "http".equals(r.scheme, ignoreCase = true) && "http".equals(a.scheme, ignoreCase = true) && r.host?.lowercase() in LOOPBACK && r.host == a.host &&
                a.rawFragment == null && a.rawUserInfo == null && r.rawPath == a.rawPath && r.rawQuery == a.rawQuery
        }

        private fun same(a: String?, b: String?): Boolean =
            a != null && b != null && MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

/** This panel's own key for [ManageOAuth]: made on first use, renewed by a factory reset, never shown. */
class OAuthKey(private val file: File?, private val random: SecureRandom = SecureRandom()) {
    private var key: ByteArray? = null

    /** [said] as a client ID that [read] opens again. */
    fun sign(said: String): String? {
        val body = hex(said.toByteArray(Charsets.UTF_8))
        return mac("client:$body")?.let { "$PREFIX$body.$it" }
    }

    fun read(id: String): String? {
        if (!id.startsWith(PREFIX) || id.length > MAX_ID) return null
        val body = id.removePrefix(PREFIX).substringBefore('.')
        val sent = id.substringAfter('.', "")
        if (!MessageDigest.isEqual(sent.toByteArray(), (mac("client:$body") ?: return null).toByteArray())) return null
        return runCatching { String(ByteArray(body.length / 2) { body.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8) }.getOrNull()
    }

    fun secret(client: String): String? = mac("secret:$client")

    @Synchronized
    fun renew() {
        key = null
        file?.delete()
    }

    private fun mac(text: String): String? {
        val k = bytes() ?: return null
        return hex(Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(k, ALGORITHM)) }.doFinal(text.toByteArray(Charsets.UTF_8)))
    }

    /** Null when the key couldn't be stored: what it signed would be refused after a restart. */
    @Synchronized
    private fun bytes(): ByteArray? {
        key?.let { return it }
        val f = file
        runCatching { f?.readBytes() }.getOrNull()?.takeIf { it.size == KEY_BYTES }?.let { key = it; return it }
        val made = ByteArray(KEY_BYTES).also(random::nextBytes)
        if (f != null) {
            val saved = runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeBytes(made)
                tmp.renameTo(f) || (f.delete() && tmp.renameTo(f))
            }.getOrDefault(false)
            if (!saved) return null
        }
        key = made
        return made
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private companion object {
        const val PREFIX = "gwapp_"
        const val ALGORITHM = "HMACSHA256"
        const val KEY_BYTES = 32
        const val MAX_ID = 8192
    }
}
