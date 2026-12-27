/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * One auth/current_user answer. Its identity distinguishes two clients even if their connection numbers,
 * user IDs and roles coincide. Only the role and ID enter the saved layout's key, never the answer itself.
 */
class HomeAccess internal constructor(internal val user: JSONObject, private val connection: Int) {
    internal val userId = (user.opt("id") as? String)?.takeIf { it.isNotBlank() }
    internal val isOwner = user.opt("is_owner") as? Boolean
    internal val isAdmin = user.opt("is_admin") as? Boolean
    internal val admin get() = isAdmin == true

    internal fun matches(answer: JSONObject?, generation: Int?) = user === answer && connection == generation

    internal fun sameRole(other: JSONObject?): Boolean =
        userId == (other?.opt("id") as? String)?.takeIf { it.isNotBlank() } &&
            isAdmin == (other?.opt("is_admin") as? Boolean) &&
            isOwner == (other?.opt("is_owner") as? Boolean)
}
