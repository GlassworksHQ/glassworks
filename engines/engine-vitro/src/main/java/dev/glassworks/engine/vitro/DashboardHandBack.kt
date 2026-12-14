/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler

/** One pending return from HA's frontend, superseded by the next location or an explicit navigation. */
internal class DashboardHandBack(private val main: Handler) {
    private var pending: Runnable? = null
    private var dialogView: String? = null
    private var openingUrl: String? = null

    fun openDialog(view: String, target: String) {
        clear()
        dialogView = view
        openingUrl = target
    }

    fun location(url: String?) {
        val wasWaiting = pending != null
        cancelPending()
        val view = dialogView ?: return
        if (url == null) return
        if (!samePage(view, url)) {
            // An initial document can precede the deep link in a fresh web session.
            // Once the dialog has opened, leaving its page ends this visit.
            if (openingUrl == null) clear()
            return
        }
        val query = url.substringBefore('#').substringAfter('?', "").split('&')
        if (query.none { it.startsWith("more-info-entity-id=") }) return
        // History can restore the identical deep link. For Info HA adds the view
        // parameter, so we can also recognize it if the bare URL was coalesced.
        if (wasWaiting || (url != openingUrl && query.any { it.startsWith("more-info-view=") })) {
            openingUrl = null
        }
    }

    fun schedule(url: String, load: (closedDialogView: String?) -> Unit) {
        val view = dialogView?.takeIf { samePage(it, url) }
        val task = Runnable {
            clear()
            load(view)
        }
        pending = task
        // HA 20261125.1 state/more-info-mixin.ts:39–72 removes the query *before*
        // awaiting showDialog. Only recover from this first bare URL if HA never
        // restores the dialog. A real close after restoration returns immediately.
        if (view != null && openingUrl != null) main.postDelayed(task, HandoffCurtain.CAP_MS)
        else main.post(task)
    }

    private fun cancelPending() {
        pending?.let(main::removeCallbacks)
        pending = null
    }

    fun clear() {
        cancelPending()
        dialogView = null
        openingUrl = null
    }
}
