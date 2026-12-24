/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** The wait of a request that HA's connection lost, to ask it again once HA is back. Main thread. */
internal class AskWhenBack(private val ctx: VitroCardContext) {
    /** The wait under way, by itself, and how to end its watch. */
    private var wait: Any? = null
    private var unwatch: (() -> Unit)? = null

    /**
     * Runs [ask] once, when a connection is up that came after the one of [epoch] ([VitroCardContext.haConnectionEpoch]
     * as the request was sent). It may be up by now, which the watch doesn't tell: that hears of changes only. One wait
     * at a time, the first.
     */
    fun begin(epoch: Long, ask: () -> Unit) {
        if (wait != null) return
        val mine = Any()
        wait = mine
        fun back() {
            if (wait !== mine) return
            cancel()
            ask()
        }
        unwatch = ctx.watchConnection { connected -> if (connected) ctx.main.post(::back) }
        if (ctx.haConnected() && ctx.haConnectionEpoch() != epoch) back()
    }

    fun cancel() {
        wait = null
        unwatch?.invoke()
        unwatch = null
    }

    companion object {
        /** Whether a call failed with HA's connection, not by HA's answer ([HaDashboardClient]'s own codes). */
        fun isLost(error: JSONObject?): Boolean = error?.optString("code").let { it == HaDashboardClient.DISCONNECTED || it == HaDashboardClient.SEND_FAILED }
    }
}
