/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The person who signed in at Home Assistant, as `auth/current_user` answers. */
data class HaUser(val name: String, val isAdmin: Boolean, /** Home Assistant's own id for them, null when it gave none. */ val id: String? = null)

/** Who a token belongs to, as Home Assistant answers: one it turns away isn't one it didn't answer about. */
sealed interface WhoIs {
    class Known(val user: HaUser) : WhoIs
    /** Home Assistant doesn't take the token (removed, run out, or its account turned off). */
    data object Refused : WhoIs
    data object NoAnswer : WhoIs
}

/** What the Manage page needs from Home Assistant. The frame's app implements it over its HA client. */
interface HaGateway {
    sealed class Tokens {
        class Ok(val accessToken: String, val refreshToken: String?, val expiresIn: Long = 1800) : Tokens() {
            override fun toString() = "Ok(<redacted>)"
        }
        /**
         * [invalidCode]: the code was used or is too old. [unreachable]: HA didn't answer. [refused]: HA no longer has the
         * sign-in. [denied]: HA has it, but doesn't let its account in now (turned off): it may come back.
         */
        class Failed(
            val reason: String, val invalidCode: Boolean = false, val unreachable: Boolean = false, val refused: Boolean = false,
            val denied: Boolean = false,
        ) : Tokens()
    }

    /** `POST <haBase>/auth/token`, `grant_type=authorization_code`, with the PKCE verifier. */
    fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String): Tokens

    /** `auth/current_user` over HA's websocket, with [accessToken]. Null when HA didn't say. */
    fun currentUser(haBase: String, accessToken: String): HaUser?

    /** [currentUser], with Home Assistant refusing the token told apart from no answer. */
    fun whoIs(haBase: String, accessToken: String): WhoIs = currentUser(haBase, accessToken)?.let(WhoIs::Known) ?: WhoIs.NoAnswer

    /** `grant_type=refresh_token`: a new access token from [refreshToken]. Not every gateway can (tests' fakes). */
    fun refresh(haBase: String, clientId: String, refreshToken: String): Tokens = Tokens.Failed(manageText("manage.auth.noRefresh"))

    /** `POST <haBase>/auth/revoke` with the refresh token: HA drops it and every access token made from it. */
    fun revoke(haBase: String, clientId: String, refreshToken: String): Boolean

    /**
     * `auth/long_lived_access_token` over HA's websocket, signed in with [accessToken]: a token of this panel's own for
     * [days], listed under the person's profile as [name]. Null when HA didn't make one.
     */
    fun createLongLived(haBase: String, accessToken: String, name: String, days: Int): String? = null

    /**
     * Deletes the long-lived token [token] in HA, signed in with that token itself (`auth/refresh_tokens` names it as the
     * current one, `auth/delete_refresh_token` ends it). True when HA ended it, or no longer takes it; false when HA
     * didn't answer.
     */
    fun endLongLived(haBase: String, token: String): Boolean = false

    /** Whether Home Assistant answers at [haBase] now, asked before a browser is sent there. */
    fun answers(haBase: String): Boolean = true
}

/**
 * The Manage page's side of "sign in with Home Assistant": the panel is the OAuth client, at the HA
 * address it uses itself, and only when that address is on the local network.
 *
 * 1. [start]: a new state and PKCE verifier, kept for [ttlMs], bound to the browser that asked (the
 *    pre-sign-in cookie). The browser goes to HA's own login page; the panel never sees the password.
 * 2. [finish]: the state must match that browser; the code is exchanged, `auth/current_user` must say
 *    `is_admin`, or the refresh token is revoked straight away. The Manage page then keeps its own session, and
 *    the administrator's sign-in with it: in memory only, for [ManageServer.KEEP_MS] at most.
 *
 * `client_id` is `http://<host>/` and the redirect `http://<host>/manage/callback`: same scheme, host and
 * port, which HA's IndieAuth accepts without fetching anything (`components/auth/indieauth.py`).
 */
class HaSignIn(
    /** Home Assistant, also for checking a token another panel's page brings ([HaTokenCheck]). */
    val gateway: HaGateway,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    /** Which addresses count as the local network. Tests add the RFC 5737 ranges their examples use. */
    private val local: (InetAddress) -> Boolean = ::isLocalAddress,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 10 * 60_000L,
    /** A problem worth a line in the log (a revoke HA didn't take). Never gets a token. */
    private val warn: (String) -> Unit = {},
    /**
     * Where a refused sign-in's token is revoked: off the web server's thread, so the refusal doesn't wait for Home
     * Assistant (CodeRabbit on #534). One thread, so a run of refusals can't take more than one at a time.
     */
    private val cleanup: (() -> Unit) -> Unit = { work -> CLEANUP.execute(work) },
) {
    class Pending(val state: String, val verifier: String, val browser: String, val haBase: String, val clientId: String,
                  val redirectUri: String, val remember: Boolean, val next: String, val createdMs: Long,
                  /** The session this browser has already and signs in again for: the new one takes its place. */
                  val replaces: String? = null)

    sealed class Result {
        /**
         * [haBase]: the HA address the person was checked against. [kept]: the administrator's Home Assistant sign-in,
         * for All panels to use without a second sign-in (#466); null when HA gave no refresh token.
         */
        class Ok(val user: HaUser, val remember: Boolean, val next: String, val haBase: String, val kept: Kept? = null,
                 val replaces: String? = null) : Result()
        class Failed(val title: String, val text: String) : Result()
    }

    /**
     * An administrator's Home Assistant sign-in, kept in memory for their Manage session (#466) so the person signs in
     * once. Either a refresh token (the session's own sign-in, renewed at `/auth/token`), or, when [longLived], a token
     * used as it is: the long-lived one this panel made from a handoff's access token, or the access token All panels
     * brought back after an app restart. It's used until [untilMs] (on the server's monotonic clock), then ended in Home
     * Assistant; one that no [until] gave a time is never used. Never logged; [toString] leaves the token out.
     */
    class Kept(val haBase: String, val clientId: String, val refreshToken: String, val longLived: Boolean = false, val untilMs: Long = 0) {
        /** The long-lived token this panel made: it has no client of its own. */
        val made get() = longLived && clientId.isEmpty()

        /** The same sign-in, used until [ms]. */
        fun until(ms: Long) = Kept(haBase, clientId, refreshToken, longLived, ms)

        override fun toString() = "Kept(haBase=$haBase, clientId=$clientId, longLived=$longLived, token=<redacted>)"
    }

    private val random = SecureRandom()
    private val pending = LinkedHashMap<String, Pending>()

    /** The URL to send the browser to, or why not. */
    fun start(haBase: String, host: String, browser: String, remember: Boolean, next: String, replaces: String? = null): Pair<String?, String?> {
        val base = haBase.trim().trimEnd('/')
        if (!isLocal(base)) return null to manageText("manage.auth.remote", "base" to base)
        val clientId = "http://$host/"
        val redirect = "http://$host$CALLBACK"
        val p = Pending(token(24), token(32), browser, base, clientId, redirect, remember, next, clock(), replaces)
        synchronized(pending) {
            prune()
            pending[p.state] = p
            while (pending.size > 100) pending.remove(pending.keys.first())
        }
        val url = base + "/auth/authorize?response_type=code&client_id=" + enc(clientId) + "&redirect_uri=" + enc(redirect) +
            "&state=" + enc(p.state) + "&code_challenge=" + enc(challenge(p.verifier)) + "&code_challenge_method=S256"
        return url to null
    }

    /** HA sent the browser back with [code] and [state]. [browser] is its pre-sign-in cookie. */
    fun finish(state: String?, code: String?, error: String?, browser: String?): Result {
        val p = synchronized(pending) { prune(); state?.let { pending.remove(it) } }
            ?: return Result.Failed(manageText("manage.auth.expired"), manageText("manage.auth.again"))
        // Another browser's state (login CSRF): refuse, the code is not used.
        if (browser == null || !MessageDigest.isEqual(browser.toByteArray(), p.browser.toByteArray())) return Result.Failed(manageText("manage.auth.error"), manageText("manage.auth.browser"))
        if (error != null) return Result.Failed(manageText("manage.auth.canceled"), manageText("manage.auth.response", "error" to error))
        if (code.isNullOrEmpty()) return Result.Failed(manageText("manage.auth.error"), manageText("manage.auth.incomplete"))
        val tokens = gateway.exchangeCode(p.haBase, p.clientId, code, p.verifier)
        if (tokens !is HaGateway.Tokens.Ok) {
            val f = tokens as HaGateway.Tokens.Failed
            return when {
                f.invalidCode -> Result.Failed(manageText("manage.auth.expired"), manageText("manage.auth.again"))
                f.unreachable -> Result.Failed(manageText("manage.auth.offline"), manageText("manage.auth.network"))
                else -> Result.Failed(manageText("manage.auth.error"), manageText("manage.auth.refused", "reason" to f.reason))
            }
        }
        var user: HaUser? = null
        try {
            user = gateway.currentUser(p.haBase, tokens.accessToken)
        } finally {
            // An administrator's sign-in is kept for their session, for All panels (#466); anyone else's is revoked
            // whatever happens next. Once more if HA didn't take it; if it still didn't, the token stays in HA (the
            // person's profile) until removed.
            if (user?.isAdmin != true) tokens.refreshToken?.let { r -> cleanup { revokeTwice(p.haBase, p.clientId, r) } }
        }
        val kept = tokens.refreshToken?.let { Kept(p.haBase, p.clientId, it) }
        return when {
            user == null -> Result.Failed(manageText("manage.auth.error"), manageText("manage.auth.unknown"))
            !user.isAdmin -> Result.Failed(manageText("manage.auth.onlyAdmin"), manageText("manage.auth.notAdmin", "name" to user.name))
            else -> Result.Ok(user, p.remember, p.next, p.haBase, kept, p.replaces)
        }
    }

    /** Ends a kept sign-in in Home Assistant: its refresh token and every access token made from it. */
    /** [again]: whether the second try may still go (the caller checks HA's address hasn't moved meanwhile). */
    fun end(k: Kept, again: () -> Boolean = { true }): Boolean =
        if (k.longLived) endLongLivedTwice(k, again) else revokeTwice(k.haBase, k.clientId, k.refreshToken, again)

    private fun endLongLivedTwice(k: Kept, again: () -> Boolean): Boolean {
        if (gateway.endLongLived(k.haBase, k.refreshToken) || (again() && gateway.endLongLived(k.haBase, k.refreshToken))) return true
        warn("Home Assistant didn't delete the Manage page's long-lived token; it stays under the user's profile until it runs out or is removed there")
        return false
    }

    /** True when Home Assistant took the revoke, at the first or the second try. */
    private fun revokeTwice(haBase: String, clientId: String, refreshToken: String, again: () -> Boolean = { true }): Boolean {
        if (gateway.revoke(haBase, clientId, refreshToken) || (again() && gateway.revoke(haBase, clientId, refreshToken))) return true
        warn("Home Assistant didn't take the revoke of the Manage sign-in's token; it stays under the user's profile until removed there")
        return false
    }

    private fun prune() {
        val now = clock()
        pending.entries.removeAll { now - it.value.createdMs >= ttlMs }
    }

    /** Whether [haBase] is on the local network, by this sign-in's way of looking names up ([Companion.isLocal]). */
    fun isLocal(haBase: String): Boolean = isLocal(haBase, resolve, local)

    private fun token(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    companion object {
        /** [cleanup]'s one thread, shared by every sign-in page in the app. */
        private val CLEANUP = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "gw-signin-cleanup").apply { isDaemon = true } }

        const val CALLBACK = "/manage/callback"

        fun isLocalAddress(a: InetAddress): Boolean =
            a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
                (a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc) // fc00::/7, unique local

        /**
         * True when [haBase]'s host is on the local network: a private, link-local or loopback address, an
         * mDNS `.local` name, or a name that resolves only to such addresses. A Nabu Casa or other public URL
         * is refused.
         */
        fun isLocal(
            haBase: String, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
            local: (InetAddress) -> Boolean = ::isLocalAddress,
        ): Boolean {
            val host = try { URI(haBase).host } catch (_: Exception) { null }?.trim('[', ']')?.lowercase() ?: return false
            if (host.isEmpty() || host.endsWith(".nabu.casa")) return false
            // mDNS names only exist on the local link (RFC 6762), and Android 10 can't resolve them itself.
            if (host.endsWith(".local")) return true
            val addrs = try { resolve(host) } catch (_: Exception) { return false }
            return addrs.isNotEmpty() && addrs.all(local)
        }

        fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}
