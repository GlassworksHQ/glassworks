/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject

/**
 * One tap on the native dashboard, sent once to the top document of the same HA view.
 * An iframe, a redirect or the previous page's port cannot run it or end its visit.
 * No action is taken from a URL, and reloading the page never repeats the tap.
 */
internal class HeaderHandoff(val url: String, private val action: HeaderAction) {
    private var document: PagePort? = null
    private var sent = false

    fun connect(port: PagePort) {
        if (!sent && port.topLevel && port.url?.let { samePage(url, it) } == true) document = port
    }

    fun message(port: PagePort, type: String, closed: () -> Unit) {
        if (port !== document) return
        when (type) {
            "ready" -> if (!sent) {
                sent = true
                port.post(JSONObject().put("type", "headerAction").put("key", action.key))
            }
            "headerClosed" -> if (sent) {
                document = null
                closed()
            }
        }
    }
}

/** A dashboard view, optionally with a dialog or header action, that HA's frontend will draw. */
internal data class FrontendVisit(val view: ViewConfig, val reason: String, val action: HeaderAction? = null, val dialog: String? = null) {
    fun target(url: String) = if (dialog == null) url else "$url${if ('?' in url) '&' else '?'}$dialog"
}

internal fun VitroView.bindFrontend(refresh: () -> Unit, open: (FrontendVisit) -> Unit) {
    onWebView = { view, reason -> open(FrontendVisit(view, reason)) }
    onMoreInfoInFrontend = { view, entityId, reason, moreInfoView ->
        val query = "more-info-entity-id=${java.net.URLEncoder.encode(entityId, "UTF-8")}" +
            (moreInfoView?.let { "&more-info-view=${java.net.URLEncoder.encode(it, "UTF-8")}" } ?: "")
        open(FrontendVisit(view, reason, dialog = query))
    }
    header.invokeAction = action@{ item ->
        val view = dashboard?.views?.getOrNull(currentViewIndex) ?: return@action
        when (item) {
            HeaderAction.REFRESH -> refresh()
            // hui-root's _showVoiceCommandDialog uses the last pipeline without starting the mic.
            HeaderAction.ASSIST -> openAssist()
            else -> open(FrontendVisit(view, item.label, action = item))
        }
    }
}
