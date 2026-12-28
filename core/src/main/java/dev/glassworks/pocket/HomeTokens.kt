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
    /** A refusal says something about the address that answered, which needn't be the dashboard's. */
    class Refresh(val at: StoredAuth, val result: TokenResult)

    fun refresh(auth: StoredAuth): Refresh? = send(auth) { client, at -> Refresh(at, client.refresh(at)) }

    fun revoke(auth: StoredAuth): Boolean = send(auth) { client, at -> client.revoke(at) } == true

    private fun mayUse(h: Home, url: String): Boolean =
        (url == h.base || url == h.other?.url || url == homes?.reach(h)) &&
            HomeReach.mayCarry(h, url, HomeReach.seen(h, on))

    /** Only the original address and one checked against it are candidates. */
    private fun secure(h: Home, auth: StoredAuth): String? {
        if (!auth.haBase.startsWith("http://") || h.localOnly || h.other?.checked != true) return null
        val url = if (FrontendUrls.sameOrigin(auth.haBase, h.other.url)) h.base else h.other.url
        return url?.takeIf { it.startsWith("https://") && mayUse(h, it) }
    }

    private fun <T> send(auth: StoredAuth, post: (HaTokenClient, StoredAuth) -> T): T? {
        if (!mayUse(home, auth.haBase)) return null
        val bound = HomeFacts.boundTo(auth.clientId)
        val preferred = secure(home, auth)?.takeIf { bound == null || FrontendUrls.sameOrigin(bound, it) }
        fun allowed(at: String): Boolean {
            val now = current() ?: return false
            if (!mayUse(now, auth.haBase) || !mayUse(now, at)) return false
            if (bound != null && !FrontendUrls.sameOrigin(bound, at)) return false
            if (at == preferred) return secure(now, auth) == at
            if (!at.startsWith("http://")) return true
            // A signed link proves the other address, but the Wi-Fi itself may just have passed the link along.
            if (now.byLink && now.sure == on.which) return false
            return secure(now, auth) == secure(home, auth)
        }
        fun ask(at: String): T? {
            if (on != HomeNetwork.now(context) || !allowed(at)) return null
            val connection = HomeConnection(context, at, on, preferred = at == preferred) { allowed(at) }
            return post(HaTokenClient(http.on(connection)), auth.copy(haBase = at))
        }
        if (preferred != null) {
            try {
                return ask(preferred)
            } catch (_: HomeConnection.Unreachable) {
                // No HTTPS connection was made. Check the home and the network again before trying the local one.
            }
        }
        return ask(auth.haBase)
    }
}
