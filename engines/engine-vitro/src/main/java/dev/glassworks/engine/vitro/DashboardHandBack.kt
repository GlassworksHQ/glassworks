/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import dev.glassworks.engine.PagePort
import org.json.JSONObject

/** One pending return from HA's frontend, superseded by the next location or an explicit navigation. */
internal class DashboardHandBack(private val main: Handler, private val hasHistory: () -> Boolean) {
    private class Visit(val view: String, target: String) {
        private val initial = Uri.parse(target)
        val entity = initial.getQueryParameter(ENTITY)
        val tab = initial.getQueryParameter(TAB)
        var arrived = false
        var shown = false
        var deadline = 0L
        var document: PagePort? = null
    }

    private var pending: Runnable? = null
    private var visit: Visit? = null
    var loading = false
    val active: Boolean get() = visit != null
    val opening: Boolean get() = visit?.shown == false

    fun openDialog(view: String, target: String) {
        clear()
        visit = Visit(view, target)
    }

    fun connect(port: PagePort) {
        val dialog = visit ?: return
        val url = port.url ?: return
        if (!port.topLevel || !samePage(dialog.view, url)) return
        val link = Uri.parse(url)
        if (link.getQueryParameter(ENTITY) != dialog.entity || link.getQueryParameter(TAB) != dialog.tab) return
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
        // A missing location says nothing about the last bare URL. Keep its idle check armed.
        if (url == null && visit != null) return false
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
        // HA adds the default tab on restoration. A slash or a change of query
        // encoding on the initial request says nothing about whether HA showed it.
        val link = Uri.parse(url)
        val addedTab = dialog.tab == null && link.getQueryParameter(TAB) != null
        if (link.getQueryParameter(ENTITY) == dialog.entity && (wasWaiting || addedTab)) {
            dialog.shown = true
        }
        return false
    }

    fun schedule(url: String, load: (closedDialogView: String?) -> Unit) {
        val dialog = visit?.takeIf { samePage(it.view, url) }
        // Start at the first stripped URL. Duplicate locations cannot extend a failed import.
        val now = SystemClock.uptimeMillis()
        if (dialog != null && dialog.deadline == 0L) dialog.deadline = now + OPEN_LIMIT_MS
        val task = object : Runnable {
            override fun run() {
                // Each fresh fallback has empty history. HA pushes its dialog entry BEFORE
                // awaiting the import (make-dialog-manager.ts:181–213). That entry can
                // outlive both the document load and an import that failed.
                if (dialog != null && !dialog.shown && SystemClock.uptimeMillis() < dialog.deadline && (loading || hasHistory())) {
                    main.postAtTime(this, dialog.deadline)
                    return
                }
                clear()
                load(dialog?.view)
            }
        }
        pending = task
        // more-info-mixin.ts:39–72 temporarily strips the query. Allow an idle page
        // that never restored it to recover even if the helper didn't connect.
        if (dialog != null && !dialog.shown) main.postAtTime(task, minOf(now + IDLE_CHECK_MS, dialog.deadline))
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
        const val ENTITY = "more-info-entity-id"
        const val TAB = "more-info-view"
        const val IDLE_CHECK_MS = 60_000L
        const val OPEN_LIMIT_MS = 90_000L
    }
}
