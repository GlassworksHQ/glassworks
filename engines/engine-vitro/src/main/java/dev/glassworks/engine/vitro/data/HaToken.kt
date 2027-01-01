/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.auth.HaAuth
import dev.glassworks.pocket.HomeConnection

/**
 * What the panel's sign-in gives Vitro's connection when it asks for a token: one, or why there is none. The two
 * reasons mean different things to the connection ([HaWsTransport]): [Transient] is waited out and tried again, as a
 * lost connection is; only [SignedOut] hands the page to the sign-in.
 */
sealed class HaToken {
    /**
     * An access token to send. [signIn] names the sign-in it belongs to ([HaAuth.Access.Ok.signIn]): it changes when
     * the panel is signed in again, as another user or the same one anew, and stays the same across refreshes.
     */
    class Ok(val token: String, val signIn: Long = 0L, val connection: HomeConnection? = null) : HaToken() {
        override fun toString() = "Ok(signIn=$signIn)"
    }

    /**
     * No token for now, for a reason that may pass: the network, a slow or restarting Home Assistant, a server error
     * from its token endpoint, or no answer in time.
     */
    data class Transient(val reason: String, val signIn: Long? = null) : HaToken()

    /** The panel isn't signed in: the sign-in was revoked at Home Assistant or deleted. */
    data class SignedOut(val reason: String, val signIn: Long? = null) : HaToken()

    /** Home Assistant answered 403 (`access_denied` or plain 403): keep the sign-in, drop the session, retry later. */
    data class Denied(val reason: String, val signIn: Long? = null) : HaToken()

    /**
     * The panel's token isn't for this server (a dashboard on another origin than the panel's Home Assistant). That
     * isn't a sign-out: the connection goes ahead with no token, and the server decides. One that lets it in runs; one
     * that refuses it (`auth_invalid`) hands the page to the sign-in, once.
     */
    data class Withheld(val reason: String) : HaToken()

    companion object {
        /** [HaAuth]'s answer: a sign-in it deleted (Home Assistant refused the refresh token) is [SignedOut]. */
        fun of(access: HaAuth.Access): HaToken = when (access) {
            is HaAuth.Access.Ok -> Ok(access.accessToken, access.signIn, access.connection)
            is HaAuth.Access.Failed -> when {
                access.signedOut -> SignedOut(access.reason, access.signIn)
                access.deniedReason != null -> Denied(access.deniedReason.orEmpty(), access.signIn)
                else -> Transient(access.reason, access.signIn)
            }
        }

        private val connecting = ThreadLocal<Boolean>()

        /** This ask, on this thread, is [toConnect]'s. */
        internal val connects: Boolean get() = connecting.get() == true

        /**
         * [ask] is for a connection opened with the token as soon as it's there, so Pocket may connect meanwhile. Said beside the
         * provider, on the thread that asks, as who wraps it has no part in that. Any other ask (the keep-alive's, an island's)
         * opens nothing.
         */
        internal fun toConnect(ask: () -> Unit) {
            connecting.set(true)
            try { ask() } finally { connecting.remove() }
        }

        /** The panel's own sign-in ([HaAuth]), for a [dev.glassworks.engine.vitro.VitroEngine]'s token provider. */
        val panel: (force: Boolean, done: (HaToken) -> Unit) -> Unit = { force, done ->
            HaAuth.accessToken(force, preconnect = connects) { a -> done(of(a)) }
        }
    }
}
