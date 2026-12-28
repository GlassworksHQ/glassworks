/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.TokenResult

/**
 * Where a particular home's long-lived sign-in can go. The dashboard keeps its own address. Neither the
 * currently open home nor a new sign-in at the same address may supply a destination for an older request.
 */
internal class HomeTokens(
    private val context: Context,
    private val http: HttpPoster,
    private val homes: Homes?,
    private val home: Home,
    private val on: HomeNetwork,
    private val current: () -> Home?,
) {
    /** A fallback answers only because an earlier endpoint could not be reached. */
    class Refresh(val at: StoredAuth, val result: TokenResult, val fallback: Boolean = false)

    fun refresh(auth: StoredAuth): Refresh? = send(auth) { client, at, fallback -> Refresh(at, client.refresh(at), fallback) }

    fun revoke(auth: StoredAuth): Boolean = send(auth) { client, at, _ -> client.revoke(at) } == true

    /** Never send the long-lived credential anywhere the current dashboard could not be opened. */
    private fun destinations(h: Home, auth: StoredAuth): List<String> {
        val routes = HomeReach.candidates(h, homes?.reach(h) ?: h.base, HomeReach.seen(h, on))
        if (!on.any || routes.none { it.url == auth.haBase }) return emptyList()
        val bound = HomeFacts.boundTo(auth.clientId)
        if (bound != null && !FrontendUrls.sameOrigin(bound, auth.haBase)) return emptyList()
        val secure = if (bound != null || h.localOnly) emptyList() else routes.map { it.url }.filter { it.startsWith("https://") }
        if (auth.haBase.startsWith("https://")) return listOf(auth.haBase) + (secure - auth.haBase)
        // A signed link can be relayed. It cannot authorize HTTP when the secure addresses are offline.
        if (h.byLink && h.sure == on.which) return secure
        return secure + auth.haBase
    }

    private fun <T> send(auth: StoredAuth, post: (HaTokenClient, StoredAuth, Boolean) -> T): T? {
        val urls = destinations(home, auth)
        fun unchanged() = current()?.let { destinations(it, auth) == urls } == true
        for ((index, at) in urls.withIndex()) {
            if (on != HomeNetwork.now(context) || !unchanged()) return null
            val connection = HomeConnection(context, at, on, preferred = at != auth.haBase || index < urls.lastIndex, allowed = ::unchanged)
            try {
                // A local HTTP dashboard normally asks HTTPS first. Neither that first choice nor the
                // dashboard's own endpoint is a backup speaking for a different server.
                val fallback = index > 0 && at != auth.haBase
                return post(HaTokenClient(http.on(connection)), auth.copy(haBase = at), fallback)
            } catch (_: HomeConnection.Unreachable) {
                // Only a DNS or TCP failure before writing anything. Any reply or TLS error ends this attempt.
            }
        }
        return null
    }
}
