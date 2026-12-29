/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject

/**
 * One pending return from HA's frontend, superseded by the next location or an explicit navigation.
 *
 * HA's dialog can also lead on to another page, a device's say (#4302). HA closes the dialog first and goes there a moment later,
 * so for that moment its address says "closed". Where it goes is [turnsBack]'s to decide, whatever comes first: the page's word
 * for it ([closed], from the extension) or the page's new address ([location]). [sidebarInView]: Home Assistant's settings are in
 * reach on this panel anyway. [isPanel]: a path is one of Home Assistant's panels, though it looks like a dashboard's. [back]
 * shows the native view again: the address HA's page was at, and the dialog's view.
 */
internal class DashboardHandBack(
    private val main: Handler, private val sidebarInView: () -> Boolean, private val isPanel: (path: String) -> Boolean,
    private val back: (url: String, closedDialogView: String?) -> Unit, private val hasHistory: () -> Boolean,
) {
    private class Visit(val view: String, target: String, val number: Int, val continuation: MoreInfoContinuation?) {
        private val initial = Uri.parse(target)
        val entity = initial.getQueryParameter(ENTITY)
        val tab = initial.getQueryParameter(TAB)
        var arrived = false
        var shown = false
        var deadline = 0L
        var document: PagePort? = null

        /** HA's page has said how the dialog ended: only closed, or on its way to another page ([leaving]). */
        var ended = false
        var leaving = false
    }

    private var visits = 0

    private var pending: Runnable? = null
    private var visit: Visit? = null
    var loading = false
    val active: Boolean get() = visit != null
    val opening: Boolean get() = visit?.shown == false

    fun openDialog(view: String, target: String, request: MoreInfoTarget? = null, owner: String? = null) {
        clear()
        visit = Visit(view, target, ++visits, request?.continuation(owner))
    }

    fun cancelContinuation() { visit?.let { it.continuation?.cancel(it.number) } }

    fun userChanged(user: String?) {
        if (visit?.continuation?.owner != user) cancelContinuation()
    }

    fun connect(port: PagePort, user: String? = null) {
        val dialog = visit ?: return
        val url = port.url ?: return
        if (!port.topLevel || !samePage(dialog.view, url)) return
        val link = Uri.parse(url)
        if (link.getQueryParameter(ENTITY) != dialog.entity || link.getQueryParameter(TAB) != dialog.tab) return
        if (dialog.document != null) cancelContinuation()
        dialog.document = port
        val message = MoreInfoMessage().put("type", "watchMoreInfo").put("visit", dialog.number)
        dialog.continuation?.attach(port, user, dialog.entity, message)
        try {
            port.post(message)
        } finally {
            message.optJSONObject("continuation")?.remove("scriptFields")
        }
    }

    // A restored History URL can be identical to the initial deep link, which Gecko
    // also reports twice on a fresh load. HA's close event disambiguates the two.
    /** [message]: which dialog has closed, and the path HA goes on `to`, if any. Of an earlier dialog, or another page: nobody's. */
    fun closed(port: PagePort, message: JSONObject) {
        val dialog = visit ?: return
        if (dialog.document !== port || message.optInt("visit") != dialog.number) return
        cancelContinuation()
        dialog.shown = true
        dialog.ended = true
        val to = if (message.isNull("to")) null else message.optString("to")
        if (to != null) {
            if (keepsOut(to)) return turnBack(dialog, to)
            // Its new address comes next, and ends the visit. If it never does, the return isn't lost ([schedule]).
            dialog.leaving = true
            pending?.let { main.removeCallbacks(it); main.postDelayed(it, WORD_MS) }
            return
        }
        pending?.let {
            main.removeCallbacks(it)
            main.post(it)
        }
    }

    /**
     * True when HA's page has gone from the dialog on to [url], out of the dashboards, and this panel keeps it from there: the
     * native view is back already.
     */
    fun turnsBack(url: String?): Boolean {
        val path = url?.let { Uri.parse(it).path }
        turning?.let { view ->
            // Gecko reports an address more than once. One that's allowed is newer than what the return was for, and goes first.
            if (url == null || path == null || samePage(view, url) || keepsOut(path)) return true
            clear()
            return false
        }
        val dialog = visit?.takeIf { it.arrived } ?: return false
        if (url == null || path == null) return false
        if (samePage(dialog.view, url) || !keepsOut(path)) return false
        turnBack(dialog, path)
        return true
    }

    /** Home Assistant's own sign-in, once its session has ended, is nobody's way out. */
    private fun keepsOut(path: String) = !sidebarInView() && !path.startsWith("/auth/") && (!likeADashboard(path) || isPanel(path))
    private fun likeADashboard(path: String) = LovelaceParser.isDashboardUrl("http://ha$path")

    /** The view it's on the way back to ([turnBack]). */
    private var turning: String? = null

    private fun turnBack(dialog: Visit, path: String) {
        // Only what kind of page: its path names a device or an automation, and a panel's is the owner's own word.
        val kind = if (likeADashboard(path)) "…" else path.trim('/').substringBefore('/')
        Log.i("VitroHandBack", "Home Assistant's dialog led to /$kind, out of reach without the sidebar: back to the dashboard")
        clear()
        turning = dialog.view
        // Kept, so that a navigation that comes in between ends it ([clear]).
        pending = Runnable {
            clear()
            back(dialog.view, dialog.view)
        }.also(main::post)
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

    fun schedule(url: String) {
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
                back(url, dialog?.view)
            }
        }
        pending = task
        // more-info-mixin.ts:39–72 temporarily strips the query. Allow an idle page
        // that never restored it to recover even if the helper didn't connect.
        when {
            dialog == null -> main.post(task)
            !dialog.shown -> main.postAtTime(task, minOf(now + IDLE_CHECK_MS, dialog.deadline))
            // Without the sidebar every way leads back here: there's nothing to wait for.
            dialog.ended && !dialog.leaving || !sidebarInView() -> main.post(task)
            // The page says in a moment whether it goes on. An engine without the extension (the legacy one, Android 6 and 7)
            // never does: a short wait covers what HA needs as a rule, but nothing makes sure of it there.
            else -> main.postDelayed(task, if (dialog.document != null) WORD_MS else NO_WORD_MS)
        }
    }

    private fun cancelPending() {
        pending?.let(main::removeCallbacks)
        pending = null
        turning = null
    }

    fun clear() {
        cancelContinuation()
        cancelPending()
        visit = null
        loading = false
    }

    private companion object {
        const val ENTITY = "more-info-entity-id"
        const val TAB = "more-info-view"
        const val IDLE_CHECK_MS = 60_000L
        const val OPEN_LIMIT_MS = 90_000L

        /** How long a closed dialog's page has to say where it goes. It takes a few turns of its event loop. */
        const val WORD_MS = 1_000L
        const val NO_WORD_MS = 150L
    }
}
