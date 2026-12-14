/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/** Decide on headers alone, before the HTTP server buffers any part of a package. */
internal fun refusesShardPost(path: String): Boolean {
    val route = path.removePrefix(ManageApi.PREFIX).removePrefix("/")
    return route == SHARDS_PAGE || route.startsWith("$SHARDS_PAGE/")
}
