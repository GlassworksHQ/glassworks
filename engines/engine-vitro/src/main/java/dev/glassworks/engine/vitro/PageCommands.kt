/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject

/**
 * Sends a card's own WebSocket command [msg] over [client]; without a connection it has failed. A service called this way
 * counts as someone acting, as one through the page's `callService` does: what comes next may be its answer (`StateDraws.acted`).
 */
internal fun VitroView.callWs(client: HaDashboardClient?, msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) {
    if (msg.optString("type") == "call_service") session?.stateDraws?.acted()
    if (client != null) client.callWs(msg, done) else done(false, null, null)
}
