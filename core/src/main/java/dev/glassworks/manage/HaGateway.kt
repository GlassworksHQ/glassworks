/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import java.net.Inet6Address
import java.net.InetAddress

/** The person who signed in at Home Assistant, as `auth/current_user` answers. */
data class HaUser(val name: String, val isAdmin: Boolean)

/** What the Manage page needs from Home Assistant. The frame's app implements it over its HA client. */
interface HaGateway {
    sealed class Tokens {
        class Ok(val accessToken: String, val refreshToken: String?, val expiresIn: Long = 1800) : Tokens() {
            override fun toString() = "Ok(<redacted>)"
        }
        /** [invalidCode]: the code was used or is too old. [unreachable]: HA didn't answer. */
        class Failed(val reason: String, val invalidCode: Boolean = false, val unreachable: Boolean = false, val refused: Boolean = false) : Tokens()
    }

    /** `POST <haBase>/auth/token`, `grant_type=authorization_code`, with the PKCE verifier. */
    fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String): Tokens

    /** `auth/current_user` over HA's websocket, with [accessToken]. Null when HA didn't say. */
    fun currentUser(haBase: String, accessToken: String): HaUser?

    /** `grant_type=refresh_token`: a new access token from [refreshToken]. Not every gateway can (tests' fakes). */
    fun refresh(haBase: String, clientId: String, refreshToken: String): Tokens = Tokens.Failed(manageText("manage.auth.noRefresh"))

    /** `POST <haBase>/auth/revoke` with the refresh token: HA drops it and every access token made from it. */
    fun revoke(haBase: String, clientId: String, refreshToken: String): Boolean

}

/** Whether [a] is on this network: site-local, link-local, loopback or unique local (fc00::/7). */
    fun isLocalAddress(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc) // fc00::/7, unique local
