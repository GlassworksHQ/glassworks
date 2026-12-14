/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.engine.PagePort
import org.json.JSONObject

/** One pending return from HA's frontend, superseded by the next location or an explicit navigation. */
internal class DashboardHandBack(private val main: Handler, private val hasHistory: () -> Boolean) {
    private class Visit(val view: String, val target: String) {
        var arrived = false
        var shown = false
        var document: PagePort? = null
    }

    private var pending: Runnable? = null
    private var visit: Visit? = null
    var loading = false

    fun openDialog(view: String, target: String) {
        clear()
        visit = Visit(view, target)
    }

    fun connect(port: PagePort) {
        val dialog = visit ?: return
        if (!port.topLevel || port.url != dialog.target) return
        dialog.document = port
        port.post(JSONObject().put("type", "watchMoreInfo"))
    }

    // A restored History URL can be identical to the initial deep link, which Gecko
    // also reports twice on a fresh load. HA's close event disambiguates the two.
    fun closed(port: PagePort) {
        val dialog = visit ?: return
        if (dialog.document !== port) return
        dialog.shown = true
        pending?.let {
            main.removeCallbacks(it)
            main.post(it)
        }
    }

    /** True if navigation left a dialog's page, so Back should remember the new destination. */
    fun location(url: String?): Boolean {
        val wasWaiting = pending != null
        cancelPending()
        val dialog = visit ?: return false
        if (url == null) return false
        if (!samePage(dialog.view, url)) {
            // A fresh web session can report its initial document before the deep link.
            if (!dialog.arrived) return false
            clear()
            return true
        }
        dialog.arrived = true
        val query = url.substringBefore('#').substringAfter('?', "").split('&')
        if (query.any { it.startsWith("more-info-entity-id=") } &&
            (wasWaiting || (url != dialog.target && query.any { it.startsWith("more-info-view=") }))) {
            dialog.shown = true
        }
        return false
    }

    fun schedule(url: String, load: (closedDialogView: String?) -> Unit) {
        val dialog = visit?.takeIf { samePage(it.view, url) }
        val task = object : Runnable {
            override fun run() {
                // Each fresh fallback has empty history. HA pushes its dialog entry BEFORE
                // awaiting the import (make-dialog-manager.ts:181–213), which can outlive
                // Gecko's page load. Check again only while still on this bare URL.
                if (dialog != null && !dialog.shown && (loading || hasHistory())) {
                    main.postDelayed(this, IDLE_CHECK_MS)
                    return
                }
                clear()
                load(dialog?.view)
            }
        }
        pending = task
        // more-info-mixin.ts:39–72 temporarily strips the query. Allow an idle page
        // that never restored it to recover even if the helper didn't connect.
        if (dialog != null && !dialog.shown) main.postDelayed(task, IDLE_CHECK_MS)
        else main.post(task)
    }

    private fun cancelPending() {
        pending?.let(main::removeCallbacks)
        pending = null
    }

    fun clear() {
        cancelPending()
        visit = null
        loading = false
    }

    private companion object {
        const val IDLE_CHECK_MS = 60_000L
    }
}
