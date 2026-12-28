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
    fun content(session: String, viewer: ManagePages.Viewer, query: Map<String, String> = emptyMap()): Content
    data class Content(val lead: String, val cards: String)
    fun post(server: ManageServer, req: HttpRequest, session: Session, viewer: ManagePages.Viewer): HttpResponse
}
