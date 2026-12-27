/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/** The account that supplied a Home layout. A new connection must confirm its own role. */
data class HomeAccess(
    val userId: String?,
    val isAdmin: Boolean,
    val isOwner: Boolean?,
    val connection: Int,
    val confirmed: Boolean,
) {
    val admin: Boolean get() = confirmed && isAdmin

    internal companion object {
        val UNKNOWN = HomeAccess(null, false, null, -1, false)

        fun of(user: JSONObject, connection: Int): HomeAccess {
            val id = (user.opt("id") as? String)?.takeIf { it.isNotBlank() }
            val admin = user.opt("is_admin") as? Boolean
            return HomeAccess(id, admin == true, user.opt("is_owner") as? Boolean, connection, id != null && admin != null)
        }
    }
}
