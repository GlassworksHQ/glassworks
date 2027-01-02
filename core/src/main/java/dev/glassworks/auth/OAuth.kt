/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.IDN
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * Home Assistant OAuth2 / IndieAuth client logic for the QR sign-in (pure JVM, see OAuthTest).
 *
 * Checked against Home Assistant 2026.11.0:
 * - `components/auth/indieauth.py` `verify_redirect_uri`: the redirect_uri is accepted without any
 *   fetch when it has the **same scheme and netloc** (host + port) as the client_id;
 *   `_parse_client_id`: http(s), no fragment/userinfo, and the host is a domain name or a *local*
 *   IP (private LAN addresses are fine).
 * - `components/auth/__init__.py` `TokenView`: form-encoded POST `/auth/token`;
 *   `grant_type=authorization_code` + `code` + `client_id` returns `access_token`, `token_type`,
 *   `refresh_token`, `expires_in` (1800), `ha_auth_provider`; codes are single use and expire after
 *   10 min (`AUTH_CODE_EXPIRATION`) → `{"error":"invalid_request","error_description":"Invalid code"}`.
 *   `grant_type=refresh_token` + `refresh_token` + `client_id` returns `access_token`, `expires_in`;
 *   the client_id must equal the one the refresh token was created for, else `invalid_request`; an
 *   unknown/revoked token gives `invalid_grant`. `POST /auth/revoke` with `token` always answers 200.
 * - frontend `src/data/auth.ts` `redirectWithAuthCode`: the phone is sent to
 *   `<redirect_uri>?code=<code>&state=<state>` (plus `&storeToken=true` if ticked).
 * - PKCE (RFC 7636, S256 only): `components/auth/login_flow.py` `LoginFlowIndexView` takes
 *   `code_challenge` + `code_challenge_method`; `__init__.py` `TokenView` `_verify_code_verifier` then
 *   requires `code_verifier` at `/auth/token`. HA before 2026.10 ignores both, so we always send them.
 */
object OAuth {
    const val SIGNIN_PORT = 8099

    /** `http://<host:port>/`: the client_id is the panel's own URL, as the phone reached it. */
    fun clientId(hostPort: String): String = "http://$hostPort/"

    fun redirectUri(hostPort: String): String = "http://$hostPort/callback"

    /**
     * Validates a `Host` header for use in the client_id: an IPv4 address or a hostname, with an
     * optional port. Anything else (userinfo, paths, IPv6 brackets we don't need) is refused.
     */
    fun sanitizeHost(host: String?): String? {
        val h = host?.trim()?.lowercase() ?: return null
        return h.takeIf { HOST_RE.matches(it) }
    }

    private val HOST_RE = Regex("^[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?(:[0-9]{1,5})?$")

    fun authorizeUrl(haBase: String, clientId: String, redirectUri: String, state: String, codeChallenge: String): String =
        trimBase(haBase) + "/auth/authorize?response_type=code" +
            "&client_id=" + enc(clientId) +
            "&redirect_uri=" + enc(redirectUri) +
            "&state=" + enc(state) +
            "&code_challenge=" + enc(codeChallenge) +
            "&code_challenge_method=S256"

    /**
     * `http://h:8123/` or `http://h:8123/lovelace/x` → `http://h:8123` (scheme://host[:port]), stripping default
     * ports (`:80` for `http`, `:443` for `https`) per RFC 6454 so origins match what browsers report. A user and
     * password in the URL aren't part of its origin: they stay out of the base the panel logs, shows and signs in to (#449).
     */
    fun origin(url: String): String? = try {
        val u = URI(url.trim())
        val scheme = u.scheme?.lowercase(Locale.ROOT)
        val host = u.host?.lowercase(Locale.ROOT)
        if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) null
        else {
            val defaultPort = if (scheme == "http") 80 else 443
            val port = u.port
            if (port == -1 || port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
        }
    } catch (_: Exception) {
        null
    }

    /**
     * `scheme://authority` as Android's Uri reads it, for URLs [origin] reads no host from: java.net.URI refuses a
     * non-ASCII host, and reads none from a name with an underscore (`home_assistant`). Percent escapes decoded, as
     * Uri's [android.net.Uri.getAuthority] reads them (`%3A` is a `:`): for the secure-context list, not for an origin
     * to load from (FrontendUrls.pathOn reads the encoded authority).
     */
    fun authority(url: String): String? =
        android.net.Uri.parse(url.trim()).let { u -> if (u.scheme.isNullOrEmpty() || u.authority.isNullOrEmpty()) null else "${u.scheme}://${u.authority}" }

    fun trimBase(url: String): String = url.trim().trimEnd('/')

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }

    /** Parses a URL query (`a=1&b=x%20y`); repeated keys keep the first value. */
    fun parseQuery(query: String?): Map<String, String> {
        if (query.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val i = part.indexOf('=')
            val k = dec(if (i < 0) part else part.substring(0, i))
            val v = if (i < 0) "" else dec(part.substring(i + 1))
            if (k !in out) out[k] = v // the first wins (putIfAbsent is API 24)
        }
        return out
    }

    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private val random = SecureRandom()

    fun randomState(): String {
        val b = ByteArray(24)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /** 32 random bytes → 43 base64url chars, inside HA's `^[A-Za-z0-9._~-]{43,128}$`. */
    fun newCodeVerifier(): String {
        val b = ByteArray(32)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /** S256: base64url (no padding) of SHA-256 over the ASCII verifier. */
    fun codeChallenge(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}

/**
 * One pending sign-in: what /signin (or /thread) promised HA, needed again at its callback.
 * [purpose] keeps the two flows apart: a /signin state is refused at /thread/callback and back.
 */
data class PendingSignIn(
    val clientId: String, val redirectUri: String, val haBase: String, val createdAt: Long,
    val purpose: String = PURPOSE_SIGNIN,
    /** PKCE secret for this sign-in. Never log it. */
    val codeVerifier: String,
    /** Where it started, so how its callback ends (#453). */
    val then: Then = Then.QR,
    /** A setup sign-in's binding cookie ([StateStore.create]), or -1. */
    val slot: Int = -1,
    /**
     * Started while the panel was signed in, by someone allowed to replace that sign-in ([SignInServer]: a browser signed
     * in to Manage, or while the panel's screen asked for a sign-in). Its callback may then replace it.
     */
    val replaces: Boolean = false,
    /** It began at the code on the panel's screen that had this with it ([SignInServer]): for what the screen says, for nothing else. */
    val shown: String? = null,
) {
    override fun toString() =
        "PendingSignIn(clientId=$clientId, redirectUri=$redirectUri, haBase=$haBase, createdAt=$createdAt, " +
            "purpose=$purpose, then=$then, slot=$slot, replaces=$replaces, codeVerifier=<redacted>)"

    companion object {
        const val PURPOSE_SIGNIN = "signin"
        const val PURPOSE_THREAD = "thread"
    }
}

/**
 * Where a sign-in started (`/signin/continue?then=…`), so how its callback ends: the QR code's done page, back to the
 * setup page in the same tab (bound to that browser), or Kiln's window, which closes as Kiln moves on by itself.
 */
enum class Then {
    QR, SETUP, KILN;

    companion object {
        fun of(param: String?) = when (param) { "setup" -> SETUP; "kiln" -> KILN; else -> QR }
    }
}

/** What the caller needs to build the authorize URL. The verifier stays in the store. */
data class NewSignIn(val state: String, val codeChallenge: String, val slot: Int = -1)

/**
 * Where a [StateStore] keeps its pending sign-ins, so they outlive the app's process: one text, sealed by the caller
 * (each sign-in holds its PKCE verifier). The panel restarts its process when Home Assistant's address first goes in
 * (KioskPrefs.engineStart), which Kiln's Home Assistant step does right before it opens the sign-in window: a sign-in
 * kept only in memory was gone by the time Home Assistant sent the person back, and its first try always ran out.
 */
interface SavedSignIns {
    fun read(): String?
    /** [text] null: none pending. Throws when it couldn't be stored; the sign-ins then live in memory alone. */
    fun write(text: String?)
}

/**
 * OAuth `state` values handed out by /signin. Single use, expire after [ttlMs] (HA's own codes live
 * 10 minutes), at most [max] outstanding (oldest dropped). Thread-safe. With [saved], every change is written through
 * before the caller hands the state out, and a new store (the next process) takes up what the last one left.
 */
class StateStore(
    private val ttlMs: Long = 10 * 60_000L,
    private val max: Int = 16,
    private val clock: () -> Long = System::currentTimeMillis,
    private val saved: SavedSignIns? = null,
    /** The clock that no date change moves: a sign-in started in this process runs out by it. */
    private val mono: () -> Long = clock,
) {
    private val pending = LinkedHashMap<String, PendingSignIn>()
    /** When this process started each of its own, on [mono]. A saved one goes by [clock], the only time a file can keep. */
    private val startedAt = HashMap<String, Long>()

    init {
        val text = saved?.let { s -> runCatching { s.read() }.onFailure { AuthLog.w("pending sign-ins can't be read", it) }.getOrNull() }
        if (text != null) {
            pending.putAll(decode(text))
            val before = pending.size
            prune()
            if (pending.size != before) save()
            if (pending.isNotEmpty()) AuthLog.i("${pending.size} pending sign-in(s) carried over from before the restart")
        }
    }

    @Synchronized
    fun create(
        clientId: String, redirectUri: String, haBase: String, purpose: String = PendingSignIn.PURPOSE_SIGNIN, then: Then = Then.QR,
        replaces: Boolean = false, shown: String? = null,
    ): NewSignIn {
        prune()
        while (pending.size >= max) pending.keys.first().let { pending.remove(it); startedAt.remove(it) }
        val s = OAuth.randomState()
        val verifier = OAuth.newCodeVerifier()
        // A setup sign-in gets a slot no other pending one holds, so its binding cookie never replaces a live one,
        // and a browser never holds more than [max] of them. There is always one free: fewer than [max] are pending.
        val slot = if (then == Then.SETUP) (0 until max).first { n -> pending.values.none { it.then == Then.SETUP && it.slot == n } } else -1
        pending[s] = PendingSignIn(clientId, redirectUri, haBase, clock(), purpose, verifier, then, slot, replaces, shown)
        startedAt[s] = mono()
        save()
        return NewSignIn(s, OAuth.codeChallenge(verifier), slot)
    }

    /**
     * Returns and removes the pending sign-in for [state], or null if unknown/expired/used, or made
     * for another [purpose] (then it is left alone).
     */
    @Synchronized
    fun consume(state: String?, purpose: String = PendingSignIn.PURPOSE_SIGNIN): PendingSignIn? {
        if (state.isNullOrEmpty()) return null
        prune()
        val p = pending[state] ?: return null
        if (p.purpose != purpose) return null
        startedAt.remove(state)
        return pending.remove(state).also { save() }
    }

    @Synchronized
    fun size(): Int { prune(); return pending.size }

    /** Drops every pending sign-in (a factory reset): none of their callbacks finishes now. */
    @Synchronized
    fun clear() {
        pending.clear()
        startedAt.clear()
        save()
    }

    private fun prune() {
        val now = clock()
        val monoNow = mono()
        pending.entries.removeAll { (state, p) -> (startedAt[state]?.let { monoNow - it } ?: (now - p.createdAt)) >= ttlMs }
        startedAt.keys.retainAll(pending.keys)
    }

    /**
     * Writes what is pending now. A failure leaves the sign-ins in memory, as before there was a [saved]: they work
     * unless the process restarts. An old copy left behind can't be used twice: its state is single use at HA too.
     */
    private fun save() {
        val s = saved ?: return
        try {
            s.write(if (pending.isEmpty()) null else encode(pending))
        } catch (t: Throwable) {
            AuthLog.w("pending sign-ins not saved; they last until the app restarts", t)
        }
    }

    private companion object {
        fun encode(pending: Map<String, PendingSignIn>): String = JSONArray().apply {
            for ((state, p) in pending) put(JSONObject()
                .put("state", state).put("client_id", p.clientId).put("redirect_uri", p.redirectUri).put("ha_base", p.haBase)
                .put("created_at", p.createdAt).put("purpose", p.purpose).put("verifier", p.codeVerifier)
                .put("then", p.then.name).put("slot", p.slot).put("replaces", p.replaces).put("shown", p.shown))
        }.toString()

        /** What [encode] wrote; anything it can't read is left out (a sign-in it drops just runs out). */
        fun decode(text: String): Map<String, PendingSignIn> {
            val a = try { JSONArray(text) } catch (_: JSONException) { return emptyMap() }
            val out = LinkedHashMap<String, PendingSignIn>()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                try {
                    val then = Then.entries.firstOrNull { it.name == o.getString("then") } ?: continue
                    out[o.getString("state")] = PendingSignIn(
                        o.getString("client_id"), o.getString("redirect_uri"), o.getString("ha_base"), o.getLong("created_at"),
                        o.getString("purpose"), o.getString("verifier"), then, o.getInt("slot"),
                        // Saved before it was recorded: no replacing.
                        o.optBoolean("replaces", false), o.optString("shown").ifEmpty { null },
                    )
                } catch (_: JSONException) {
                }
            }
            return out
        }
    }
}

/** Parsed `/auth/token` reply. */
sealed class TokenResult {
    data class Ok(
        val accessToken: String,
        val expiresIn: Long,
        /** Only for grant_type=authorization_code. */
        val refreshToken: String?,
    ) : TokenResult() {
        override fun toString() = "Ok(expiresIn=$expiresIn, refreshToken=${if (refreshToken != null) "<set>" else "none"})"
    }

    /** OAuth error (`invalid_grant`, `invalid_request`, `access_denied`, …) or a transport problem. */
    data class Error(val code: String, val description: String, val httpStatus: Int) : TokenResult() {
        /** HA 400 `invalid_grant`: the refresh token is unknown or revoked, so the sign-in is gone. */
        val isRevoked: Boolean get() = code == "invalid_grant" && httpStatus == 400
        /** HA 403 (`access_denied` or plain 403 from IP ban) or 400 `invalid_request` (refused client ID): keep the sign-in, show "Not allowed", cap retries. */
        val isDenied: Boolean get() =
            (httpStatus == 403 && (code == "access_denied" || code == "http_403")) ||
                (httpStatus == 400 && code == "invalid_request")
        val isInvalidCode: Boolean get() = code == "invalid_request" && description.contains("code", ignoreCase = true)
    }

    companion object {
        fun parse(status: Int, body: String): TokenResult {
            val json = try { JSONObject(body) } catch (_: JSONException) { null }
            if (status in 200..299 && json != null) {
                val at = json.optString("access_token", "")
                if (at.isNotEmpty()) {
                    return Ok(at, json.optLong("expires_in", 1800L), json.optString("refresh_token", "").ifEmpty { null })
                }
                return Error("invalid_response", "no access_token in reply", status)
            }
            if (json != null && json.has("error")) {
                return Error(json.optString("error"), json.optString("error_description", ""), status)
            }
            return Error(if (status <= 0) "network_error" else "http_$status", body.take(200), status)
        }
    }
}

/**
 * Caches the access token until [marginMs] before it expires (`expires_in` is 1800 s on HA).
 * Thread-safe.
 */
class AccessTokenCache(private val marginMs: Long = 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private var token: String? = null
    private var expiresAt = 0L

    /**
     * The sign-in the cached token is for: a new one starts with [replace], and [clear] ends one. A refresh reads it
     * before it reads the sign-in it refreshes, and caches its answer only while it still holds ([putIf]).
     * Volatile so cross-component callers can read the current sign-in number without taking any lock.
     */
    @Volatile private var generation = 0L

    fun generation(): Long = generation

    @Synchronized
    fun put(accessToken: String, expiresInSec: Long) {
        token = accessToken
        expiresAt = clock() + expiresInSec * 1000L
    }

    /** A new sign-in's first token: it replaces what was cached, and starts the next [generation]. */
    @Synchronized
    fun replace(accessToken: String, expiresInSec: Long) {
        put(accessToken, expiresInSec)
        generation++
    }

    /**
     * Caches a refreshed token, unless a sign-in replaced or cleared the cache since [generation] was read: a refresh
     * of the old sign-in that finishes late never puts its token over the new one's. Checked and written under one
     * lock, the lock [replace] and [clear] take.
     */
    @Synchronized
    fun putIf(generation: Long, accessToken: String, expiresInSec: Long): Boolean {
        if (generation != this.generation) return false
        put(accessToken, expiresInSec)
        return true
    }

    /** The cached token if it is still valid for at least the margin. */
    @Synchronized
    fun get(): String? = token?.takeIf { clock() < expiresAt - marginMs }

    /** Seconds left (for the frontend's `expires_in`). */
    @Synchronized
    fun secondsLeft(): Long = ((expiresAt - clock()) / 1000L).coerceAtLeast(0L)

    /** Forgets the token, and not the sign-in it's for: the next one comes from a refresh, in the same [generation]. */
    @Synchronized
    fun drop() { token = null; expiresAt = 0L }

    /** Ends the sign-in's cache (signed out, or a sign-in stored another way): the next [generation] starts. */
    @Synchronized
    fun clear() { token = null; expiresAt = 0L; generation++ }
}

/** One atomic read of the stored sign-in: never split across two Keystore lookups. */
sealed interface AuthRead {
    data class Present(val auth: StoredAuth) : AuthRead
    data object Absent : AuthRead
    data object Unavailable : AuthRead
}

/** What is stored after a successful sign-in. Never log [refreshToken]. */
data class StoredAuth(val haBase: String, val clientId: String, val refreshToken: String) {
    override fun toString() = "StoredAuth(haBase=$haBase, clientId=$clientId, refreshToken=<redacted>)"

    /**
     * False when the dashboard's Home Assistant ([base]) has another origin than this sign-in's: a DHCP move, https
     * turned on at the same host, or another Home Assistant (#467). The panel can't prove which device answers
     * there (discovery trusts the LAN, and HA's mDNS uuid is public), so the token goes to neither address.
     */
    fun isFor(base: String?): Boolean = base == null || FrontendUrls.sameOrigin(base, haBase)

    /**
     * Whether this sign-in, replaced by [next], is to be revoked at Home Assistant: it is another refresh token, and
     * still for the dashboard's Home Assistant ([base]). A sign-in for an address the panel has moved away from is
     * never sent there ([isFor]).
     */
    fun revokeWhenReplacedBy(next: StoredAuth, base: String?): Boolean = next.refreshToken != refreshToken && isFor(base)
}

/**
 * URLs the kiosk loads in GeckoView once the panel is signed in. The HA frontend switches to the
 * external auth bridge when `window.externalApp` exists or the query contains `external_auth=1`
 * (frontend `src/data/external.ts` `isExternal`); the content script only installs the bridge on
 * pages carrying the flag, so the app adds it to every top-level HA page load.
 */
object FrontendUrls {
    const val FLAG = "external_auth=1"

    fun hasFlag(url: String): Boolean {
        val q = url.substringBefore('#').substringAfter('?', "")
        return q.split('&').any { it == FLAG }
    }

    /** Adds `external_auth=1` to the query, keeping any fragment. */
    fun withFlag(url: String): String {
        if (hasFlag(url)) return url
        val hash = url.indexOf('#')
        val main = if (hash >= 0) url.substring(0, hash) else url
        val frag = if (hash >= 0) url.substring(hash) else ""
        val sep = when {
            !main.contains('?') -> "?"
            main.endsWith("?") || main.endsWith("&") -> ""
            else -> "&"
        }
        return main + sep + FLAG + frag
    }

    fun sameOrigin(url: String?, base: String?): Boolean {
        if (url == null || base == null) return false
        val a = OAuth.origin(url) ?: return false
        return a == OAuth.origin(base)
    }

    /**
     * [ref] as a URL an engine can load. A path on Home Assistant (`/history`, `logbook?entity_id=light.x`,
     * `/lovelace/0#top`) goes on [base]'s origin, its query and fragment kept as they are; a URL with a scheme
     * (`http://…`, `about:blank`) stays as it is. Null for a blank [ref], or a path with nowhere to go ([pathOn]).
     *
     * A bare path reaches no engine as one: GeckoView doesn't load it, and the legacy engine's lockdown refuses it as
     * "a URL without a network origin", so Vitro's fallback showed "This address isn't the Home Assistant address…"
     * for `--es open /history` on Android 6.
     */
    fun resolve(ref: String?, base: String?): String? {
        val r = ref?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (SCHEME.containsMatchIn(r)) r else pathOn(base, r)
    }

    /**
     * [path] on [base]'s origin ([OAuth.origin]: lower case, the default port dropped, as #983 writes Home Assistant's
     * address), with a `/` before it if it has none. Home Assistant serves its frontend at the root, so a path in
     * [base] (the dashboard's own) is no prefix. Null when [base] has no http(s) origin, for a scheme-relative `//host`
     * (it names a host, not a path) and for a control character.
     *
     * The result is the origin's text, then `/`, then [path]: nothing in [path] can end the authority early or name
     * another host, whatever a browser reads a `\`, `@` or `%2F` as. Keep it a string join: an RFC 3986 or WHATWG
     * resolver (`URI.resolve`, `Uri.withAppendedPath`) reads `//evil.example` or `\\evil.example` as a host
     * (FrontendUrlsResolveTest's hostile table, LockdownPolicyTest).
     */
    fun pathOn(base: String?, path: String): String? {
        if (path.startsWith("//") || path.any { it.code < 0x20 || it.code == 0x7f }) return null
        val origin = base?.let(::originOf) ?: return null
        return origin + if (path.startsWith("/")) path else "/$path"
    }

    /**
     * [url]'s origin as the app loads from it: [OAuth.origin], else for a host java.net.URI reads none from
     * (`home_assistant`, an IDN) as Android's Uri reads it ([authorityOrigin]). Lower case, the default port dropped.
     */
    fun originOf(url: String): String? = OAuth.origin(url) ?: authorityOrigin(url)

    /**
     * True when [url] is a page of [dashboard], the one the panel is set to: the same origin ([originOf]) and, whatever
     * the query (`external_auth=1`), the same dashboard. A dashboard set without a view (`/dashboard-wall`) is on any
     * of its views (`/dashboard-wall/0`, as Vitro reports the one on screen), and Home Assistant's root (`/`) is on
     * the panel it opens ([firstView]: the user's default one, whichever that is), or, while that isn't known, on
     * its Home panel (`/home`) or Overview (`/lovelace/…`).
     */
    fun onDashboard(url: String, dashboard: String, firstView: String? = null): Boolean {
        val a = originOf(url) ?: return false
        if (a != originOf(dashboard)) return false
        val u = segments(url)
        val d = segments(dashboard)
        return when {
            d.isEmpty() -> {
                val opened = firstView?.takeIf { originOf(it) == a }?.let(::segments)?.firstOrNull()
                u.isEmpty() || if (opened != null) u[0] == opened else u[0] == "home" || u[0] == "lovelace"
            }
            d.size == 1 -> u.isNotEmpty() && u[0] == d[0] && u.size <= 2
            else -> u == d
        }
    }

    /**
     * The starting view for [onDashboard] and [shouldReturnOnIdle]: where the engine says the panel's address starts
     * [now] ([dev.glassworks.engine.Page.startOf]), or the view that [opened] when it doesn't say, or names only the
     * dashboard that one is of.
     */
    fun startView(now: String?, opened: String?): String? {
        val start = now?.let(::segments) ?: return opened
        val onlyNamesIt = start.size < 2 && opened != null && originOf(opened) == originOf(now) && segments(opened).firstOrNull() == start.firstOrNull()
        return if (onlyNamesIt) opened else now
    }

    /** Home accepts any view of a dashboard saved without a view. Idle returns to its starting view. */
    fun shouldReturnOnIdle(url: String?, dashboard: String, firstView: String? = null): Boolean {
        val origin = url?.let(::originOf) ?: return false
        if (origin != originOf(dashboard)) return false
        val view = viewPath(url)
        val start = viewPath(dashboard)
        if (view.firstOrNull() == "auth" || view == start) return false
        if (start.size < 2 && firstView != null && originOf(firstView) == origin) {
            val first = viewPath(firstView)
            if (first != start && (start.isEmpty() || first.firstOrNull() == start.first())) {
                return view != first && !(first.size == 1 && view == first + "0")
            }
        }
        return when (start.size) {
            0 -> view != listOf("home") && view != listOf("lovelace") && view != listOf("lovelace", "0")
            1 -> view != start + "0"
            else -> true
        }
    }

    private fun viewPath(url: String) = segments(url).map { android.net.Uri.decode(it) }

    /** [url]'s path, as its segments: after the authority, before any query or fragment. */
    private fun segments(url: String): List<String> {
        val rest = url.trim().substringAfter("://", "")
        val path = rest.dropWhile { it != '/' && it != '?' && it != '#' }.substringBefore('?').substringBefore('#')
        return path.split('/').filter { it.isNotEmpty() }
    }

    /**
     * [base]'s origin as Android's Uri reads its authority, for a host java.net.URI reads none from (`home_assistant`,
     * an IDN), as the engines start with it ([dev.glassworks.KioskPrefs.engineStart]): http(s) only, lower case, a
     * non-ASCII host in punycode (as Gecko and the legacy lockdown's `Origin.of` write it), the default port dropped.
     *
     * The authority is read encoded: [android.net.Uri.getAuthority] decodes, and `ha_x%3A99` would read as port 99, a
     * different origin than the one the dashboard names. Null for an escape, user info, an IPv6 literal (java.net.URI
     * reads those), a port that isn't one, a character that could end the authority or name another host (also once
     * IDNA maps a fullwidth `／` to `/`), and an IDNA deviation character (ß, ς, ZWNJ, ZWJ: Android's IDNA 2003 and
     * Gecko's UTS 46 write those hosts differently, as `Origin.of` refuses them).
     */
    private fun authorityOrigin(base: String): String? {
        val u = android.net.Uri.parse(base.trim()) ?: return null
        val scheme = u.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val raw = u.encodedAuthority?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.any { it in "%@[]" } || DEVIATION.containsMatchIn(raw)) return null
        val colon = raw.lastIndexOf(':')
        val host = if (colon >= 0) raw.substring(0, colon) else raw
        val port = if (colon >= 0) raw.substring(colon + 1) else ""
        if (colon >= 0 && (port.isEmpty() || !port.all { it in '0'..'9' } || port.toIntOrNull()?.takeIf { it in 1..65535 } == null)) return null
        val ascii = if (host.all { it.code < 0x80 }) host else runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrNull() ?: return null
        val h = ascii.lowercase(Locale.ROOT)
        if (h.isEmpty() || h.any { it in "@\\/?#%:[]" || it.isWhitespace() || it.code < 0x20 || it.code >= 0x7f }) return null
        val defaultPort = if (scheme == "http") "80" else "443"
        return if (port.isEmpty() || port.trimStart('0') == defaultPort) "$scheme://$h" else "$scheme://$h:$port"
    }

    private val DEVIATION = Regex("[\\u00df\\u03c2\\u200c\\u200d]")

    /** A URL's scheme (RFC 3986): `http:`, `about:`. `homeassistant.local:8123/x` reads as one too, and stays as it is. */
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    private fun path(url: String): String = try { java.net.URI(url).rawPath ?: "/" } catch (_: Exception) { "/" }

    /** HA's login page (what an unauthenticated frontend redirects to). */
    fun isAuthorizePage(url: String?, base: String?): Boolean =
        url != null && sameOrigin(url, base) && path(url).startsWith("/auth/authorize")

    /** A top-level HA page load that should get the flag (not the /auth/ or /api/ endpoints). */
    fun needsFlag(url: String, base: String?): Boolean {
        if (!sameOrigin(url, base) || hasFlag(url)) return false
        val p = path(url)
        return !p.startsWith("/auth/") && !p.startsWith("/api/")
    }
}
