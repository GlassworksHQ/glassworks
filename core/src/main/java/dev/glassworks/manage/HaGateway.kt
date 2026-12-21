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
    /** `auth/current_user` over HA's websocket, with [accessToken]. Null when HA didn't say. */
    fun currentUser(haBase: String, accessToken: String): HaUser?

}

/** Whether [a] is on this network: site-local, link-local, loopback or unique local (fc00::/7). */
    fun isLocalAddress(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc) // fc00::/7, unique local
