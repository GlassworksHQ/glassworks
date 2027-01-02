/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.HttpClient
import dev.glassworks.net.SocketConnector
import dev.glassworks.pocket.HomeConnection
import java.io.IOException

/** Minimal HTTP for the auth endpoints; an interface so tests can use a fake HA. */
interface HttpPoster {
    /** A request on the network that allowed it. In-memory test doubles have no sockets to bind. */
    fun on(connection: HomeConnection): HttpPoster = this

    /** POSTs a form body; returns (status, body). Status <= 0 means the request didn't complete. */
    fun postForm(url: String, body: String): Pair<Int, String>

    /** GET; returns (status, body), body capped at [maxBytes]. */
    fun get(url: String, maxBytes: Int = 64 * 1024): Pair<Int, String>

    /** [get], for whoever has to say what went wrong: a request that didn't complete throws why. */
    @Throws(IOException::class)
    fun getOrThrow(url: String, maxBytes: Int = 64 * 1024): Pair<Int, String> =
        get(url, maxBytes).also { (status, why) -> if (status <= 0) throw IOException(why) }

    /** [get] that's over after [withinMs], whatever has come by then. */
    fun getWithin(url: String, maxBytes: Int, withinMs: Int): Pair<Int, String> = get(url, maxBytes)
}

/**
 * [HttpPoster] over [HttpClient], which connects to Home Assistant as a browser does ([HappyEyeballs]): a `.local`
 * name that also resolves to an IPv6 address the panel can't reach still connects over IPv4 at once.
 * [timeoutMs] bounds the connect and each read.
 */
class UrlConnectionPoster(
    private val timeoutMs: Int = 10_000,
    connector: SocketConnector = HappyEyeballs(),
    private val readTimeoutMs: Int = timeoutMs,
) : HttpPoster {
    private val connection = connector as? HomeConnection
    private val http = HttpClient(connector, timeoutMs, readTimeoutMs)

    override fun on(connection: HomeConnection) = UrlConnectionPoster(timeoutMs, connection, readTimeoutMs)

    override fun postForm(url: String, body: String): Pair<Int, String> = call {
        http.request("POST", url, mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json"),
            body.toByteArray(Charsets.UTF_8), maxBytes = 256 * 1024, beforeSend = { connection?.checkHttp(url) })
    }

    override fun get(url: String, maxBytes: Int): Pair<Int, String> = call { ask(url, maxBytes) }

    override fun getOrThrow(url: String, maxBytes: Int): Pair<Int, String> = ask(url, maxBytes).let { it.status to it.body.toString(Charsets.UTF_8) }

    private fun ask(url: String, maxBytes: Int) = http.request("GET", url, maxBytes = maxBytes, beforeSend = { connection?.checkHttp(url) })

    override fun getWithin(url: String, maxBytes: Int, withinMs: Int): Pair<Int, String> =
        if (withinMs <= 0) -1 to "too_late" else call { http.request("GET", url, maxBytes = maxBytes, withinMs = withinMs, beforeSend = { connection?.checkHttp(url) }) }

    private fun call(request: () -> HttpClient.Response): Pair<Int, String> = try {
        request().let { it.status to it.body.toString(Charsets.UTF_8) }
    } catch (e: HomeConnection.Unreachable) {
        throw e // only for a preferred address, before any request went out
    } catch (e: IOException) {
        -1 to (e.message ?: e.javaClass.simpleName)
    }
}

/** `/auth/token` and `/auth/revoke` calls (Home Assistant `components/auth/__init__.py`). */
class HaTokenClient(private val http: HttpPoster) {
    internal fun on(connection: HomeConnection) = HaTokenClient(http.on(connection))

    fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String): TokenResult {
        val (status, body) = http.postForm(
            OAuth.trimBase(haBase) + "/auth/token",
            OAuth.form("grant_type" to "authorization_code", "code" to code, "client_id" to clientId,
                "code_verifier" to codeVerifier),
        )
        return TokenResult.parse(status, body)
    }

    fun refresh(auth: StoredAuth): TokenResult {
        val (status, body) = http.postForm(
            OAuth.trimBase(auth.haBase) + "/auth/token",
            OAuth.form("grant_type" to "refresh_token", "refresh_token" to auth.refreshToken, "client_id" to auth.clientId),
        )
        return TokenResult.parse(status, body)
    }

    /**
     * True when Home Assistant took it: HA answers 200 to every revoke, even of a token it doesn't know. A transport
     * error or any other status (a proxy's 502 or 503 in front of HA) isn't a revoke (CodeRabbit on #534).
     */
    fun revoke(auth: StoredAuth): Boolean =
        http.postForm(OAuth.trimBase(auth.haBase) + "/auth/revoke", OAuth.form("token" to auth.refreshToken)).first in 200..299

    /**
     * Whether Home Assistant answers at [haBase], within [ANSWER_MS]: the list its login page starts with, which it gives
     * without a token. A 5xx is a proxy in front of one that's down, or one that's still starting.
     */
    fun answers(haBase: String): Boolean =
        http.getWithin(OAuth.trimBase(haBase) + "/auth/providers", maxBytes = 64 * 1024, withinMs = ANSWER_MS).first in 1..499

    private companion object {
        /** Someone waits for the page while it's asked. */
        const val ANSWER_MS = 4_000
    }
}
