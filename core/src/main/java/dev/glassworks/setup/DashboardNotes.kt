/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.util.Log
import android.widget.FrameLayout

/**
 * What setup left to ask ([PermissionNote]) or to say ([ShardsNote]), on the dashboard, one at a time. Each is made when it's
 * first needed: most panels never make one. Main thread.
 */
class DashboardNotes(
    private val activity: Activity,
    private val root: () -> FrameLayout,
    private val permissions: StartupPermissions,
    private val shards: () -> ShardsInSetup?,
    /** This device lets the app turn the screen on only with its notifications ([dev.glassworks.frame.Frame.wakeNeedsNotifications]). */
    private val wakeNeedsNotifications: Boolean,
    private val restart: () -> Unit,
    /** Something was answered: what waits for the notes may come. */
    private val changed: () -> Unit,
) {
    private val permissionNote = lazy {
        PermissionNote(activity, wakeNeedsNotifications).apply {
            onAsk = { permissions.ask(it); changed() }
            onLater = { permissions.later(it); changed() }
            root().addView(this, FrameLayout.LayoutParams(-1, -1))
        }
    }
    private val shardsNote = lazy {
        ShardsNote(activity).apply {
            onTold = { says -> shards()?.told(says.those); changed() }
            onRestart = { says -> shards()?.told(says.those); restart() }
            root().addView(this, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /** One is on the dashboard, or was and only steps aside: its place isn't free for the corner hint meanwhile. */
    var up = false
        private set

    /**
     * Shows what there is, once nothing has the dashboard or is over it ([covered]). [drawn]: Home Assistant's own page is there,
     * and it's not its login page. Android's questions come before the news of a shard. Every setup tick.
     */
    fun sync(covered: Boolean, drawn: Boolean) {
        val asks = if (covered || !drawn) emptyList() else permissions.toExplain()
        if (asks.isNotEmpty() || permissionNote.isInitialized()) permissionNote.value.run {
            if (isShowing != asks.isNotEmpty()) Log.i(TAG, "Permission note: ${if (isShowing) "hidden" else "shown"}")
            show(asks)
        }
        val says = if (covered || asks.isNotEmpty()) null else shards()?.let(ShardsNote::of)
        if (says != null || shardsNote.isInitialized()) shardsNote.value.run {
            if (isShowing != (says != null)) Log.i(TAG, "Shards note: ${if (isShowing) "hidden" else "shown"}")
            show(says)
        }
        if (!covered) up = asks.isNotEmpty() || says != null
    }

    private companion object { const val TAG = "Glassworks" }
}
