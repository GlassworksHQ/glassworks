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
     */
    private var generation = 0L

    @Synchronized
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

    /** Ends the sign-in's cache (signed out, or a sign-in stored another way): the next [generation] starts. */
    @Synchronized
    fun clear() { token = null; expiresAt = 0L; generation++ }
}

/** What is stored after a successful sign-in. Never log [refreshToken]. */
data class StoredAuth(val haBase: String, val clientId: String, val refreshToken: String) {
    override fun toString() = "StoredAuth(haBase=$haBase, clientId=$clientId, refreshToken=<redacted>)"

    /** A long-lived access token typed in by hand: [refreshToken] is the token itself, never refreshed or revoked. */
    val longLived: Boolean get() = clientId == CLIENT_LONG_LIVED

    companion object {
        const val CLIENT_LONG_LIVED = "long_lived"
    }

    /**
     * False when the dashboard's Home Assistant ([base]) has another origin than this sign-in's: a DHCP move, https
     * turned on at the same host, or another Home Assistant (#467). The panel can't prove which device answers
     * there (discovery trusts the LAN, and HA's mDNS uuid is public), so the token goes to neither address.
     */
    fun isFor(base: String?): Boolean = base == null || FrontendUrls.sameOrigin(base, haBase)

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
     * what HA's frontend shows for it: its Home panel (`/home`, 2026.11's default panel) or Overview (`/lovelace/…`).
     */
    fun onDashboard(url: String, dashboard: String): Boolean {
        val a = originOf(url) ?: return false
        if (a != originOf(dashboard)) return false
        val u = segments(url)
        val d = segments(dashboard)
        return when {
            d.isEmpty() -> u.isEmpty() || u[0] == "home" || u[0] == "lovelace"
            d.size == 1 -> u.isNotEmpty() && u[0] == d[0] && u.size <= 2
            else -> u == d
        }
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
