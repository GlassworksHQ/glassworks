/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse

/** An optional addition to the Shards page. The server checks the session, CSRF and administrator first. */
interface ManageExtensions {
    val uploadPath: String
    val actions: Set<String>
    fun checkUpdates()
    /** [typed]: what this browser had typed in a form here before it had to sign in again, by the field's place ([LINK], [CATALOG]). */
    fun content(session: String, viewer: ManagePages.Viewer, query: Map<String, String> = emptyMap(), typed: Map<String, String> = emptyMap()): Content

    /** The same person's browser signed in again: its session [was] is [now]. */
    fun signedInAgain(was: String, now: String) {}

    data class Content(val lead: String, val cards: String)
    fun post(server: ManageServer, req: HttpRequest, session: Session, viewer: ManagePages.Viewer): HttpResponse

    companion object {
        /** The fields of [content]'s `typed`: a shard's link, and a catalog's. */
        const val LINK = "link"
        const val CATALOG = "catalog"
    }
}
