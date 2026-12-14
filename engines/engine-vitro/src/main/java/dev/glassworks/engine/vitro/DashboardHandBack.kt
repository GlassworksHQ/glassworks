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
        val hadBareView = pending != null
        pending?.let(main::removeCallbacks)
        pending = null
        val view = dialogView ?: return
        if (url == null) return
        if (!samePage(view, url)) {
            clear()
        } else if (url != view && (hadBareView || url != openingUrl)) {
            // HA restores the query after showDialog. For History it can be identical to
            // the original deep link. For Info it adds more-info-view=info.
            openingUrl = null
        }
    }

    fun schedule(url: String, load: (closedDialogView: String?) -> Unit) {
        val view = dialogView
        val task = Runnable {
            clear()
            load(view)
        }
        pending = task
        // HA 20261125.1 state/more-info-mixin.ts:39–72 removes the query *before*
        // awaiting showDialog. Only recover from this first bare URL if HA never
        // restores the dialog. A real close after restoration returns immediately.
        if (url == view && openingUrl != null) main.postDelayed(task, HandoffCurtain.CAP_MS)
        else main.post(task)
    }

    fun clear() {
        pending?.let(main::removeCallbacks)
        pending = null
        dialogView = null
        openingUrl = null
    }
}
