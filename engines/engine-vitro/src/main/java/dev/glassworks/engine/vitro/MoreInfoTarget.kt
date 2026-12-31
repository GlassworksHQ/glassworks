/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.Page
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject

/** HA's URL accepts tabs only. These requests belong to one native tap, never to a URL or its reload. */
internal enum class MoreInfoKind(val key: String) {
    BROWSE_MEDIA("browse_media"), SIREN_CONTROLS("siren_controls"), SEGMENT_MAPPING("segment_mapping"),
    EDIT_COLORS("edit_colors"), EDIT_POSITIONS("edit_positions"), EDIT_PRESETS("edit_presets");

    companion object {
        fun editor(domain: String): MoreInfoKind? = when (domain) {
            "light" -> EDIT_COLORS
            "cover", "valve" -> EDIT_POSITIONS
            "timer" -> EDIT_PRESETS
            else -> null
        }
    }
}

internal class MoreInfoTarget(view: String?, val parents: List<String> = emptyList(), val fields: ScriptFields? = null) {
    val kind = MoreInfoKind.entries.firstOrNull { it.key == view }
    val tab = view?.takeIf { kind == null && it != "info" }

    fun urlTab(legacy: Boolean) = if (legacy && kind == MoreInfoKind.SEGMENT_MAPPING) "settings" else tab

    fun continuation(owner: String?): MoreInfoContinuation? {
        if (owner.isNullOrBlank()) {
            fields?.clear()
            return null
        }
        if (kind == null && parents.isEmpty() && fields == null) return null
        return MoreInfoContinuation(this, owner)
    }
}

/**
 * Opens HA's dialog for [entityId] over the current dashboard, on [moreInfoView] or the default tab.
 * Returns false without closing the native sheet if the page or [VitroView.onMoreInfoInFrontend] is missing.
 */
internal fun VitroView.moreInfoInFrontend(entityId: String, moreInfoView: String?, reason: String, fields: ScriptFields? = null): Boolean {
    val inFrontend = onMoreInfoInFrontend ?: return false
    val shown = dashboard?.views?.getOrNull(currentViewIndex) ?: return false
    closeMoreInfo()
    inFrontend(shown, entityId, reason, MoreInfoTarget(moreInfoView, fields = fields))
    return true
}

/** Only the first matching document may take the request. Stop its delayed dialog imports on navigation or sign-out. */
internal class MoreInfoContinuation(private val target: MoreInfoTarget, val owner: String) {
    private var sent = false
    private var page: PagePort? = null

    fun attach(port: PagePort, user: String?, entity: String?, message: JSONObject) {
        if (sent) return
        sent = true
        val initial = target.fields?.take()
        if (owner != user || entity.isNullOrBlank()) return
        val origin = PanelOrigin.of(port.url) ?: return
        page = port
        val continuation = MoreInfoMessage().put("origin", origin).put("userId", owner)
            .put("entityId", entity).put("kind", target.kind?.key).put("parents", JSONArray(target.parents))
        if (entity == target.fields?.entity && entity.startsWith("script.") && target.kind == null) continuation.put("scriptFields", initial)
        message.put("continuation", continuation)
    }

    fun cancel(visit: Int) {
        target.fields?.clear()
        sent = true
        val old = page ?: return
        page = null
        // The old document may already have disconnected.
        runCatching { old.post(JSONObject().put("type", "cancelMoreInfo").put("visit", visit)) }
    }
}

/** In the page in front as it opens, which a change queued before it may have made the other one. A hidden page opens no dialog. */
internal fun Page?.openMoreInfoInFront(message: JSONObject, native: (String) -> Unit) {
    if (this != null) post(message)
    else message.optString("entityId").takeIf { it.isNotEmpty() }?.let(native)
}

/** [base]: Home Assistant's page opens it only for its own address (content.js). */
internal fun moreInfoMessage(base: String, entityId: String) =
    JSONObject().put("type", "moreInfo").put("entityId", entityId).put("base", base)
