/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * What a page's session asks of its [client], the current one at the time. While there's none, a request fails at once,
 * as it does when the connection is gone, so a card never waits for an answer nobody will give.
 *
 * [onServiceCall] hears each service a card calls through [call]: someone acted, as with the page's own service calls,
 * so what comes next may be the answer and is drawn at once (`StateDraws.acted`).
 */
internal class ClientRequests(private val onServiceCall: () -> Unit = {}, private val client: () -> HaDashboardClient?) {
    /** [HaDashboardClient.callWs]. */
    fun call(msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) {
        if (msg.optString("type") == "call_service") onServiceCall()
        client()?.callWs(msg, done) ?: done(false, null, null)
    }

    data class Connection(val client: HaDashboardClient, val generation: Int)

    /** Which connection a request goes to now: another one is never equal to it. Null while there's none. */
    fun connection(): Connection? = client()?.let { c -> c.connection?.let { Connection(c, it) } }

    /** [HaDashboardClient.subscribeWs], held across connections. */
    fun subscribe(msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit =
        client()?.subscribeWs(msg, onEvent, onError) ?: none(onError)

    /** [HaDashboardClient.subscribeWsFresh]. */
    fun subscribeFresh(message: () -> JSONObject, onEvent: (event: JSONObject, first: Boolean) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit =
        client()?.subscribeWsFresh(message, onEvent, onError) ?: none(onError)

    /**
     * [HaDashboardClient.subscribeWs] on this connection only: an island starts its subscriptions again itself after a
     * reconnect (each page's own `resubscribe` and `preCheck`), so the client doesn't hold them.
     */
    fun subscribeStarted(msg: JSONObject, onStarted: () -> Unit, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit =
        client()?.subscribeWs(msg, onEvent, onError, resubscribe = false, onStarted = onStarted) ?: none(onError)

    private fun none(onError: (JSONObject?) -> Unit): () -> Unit {
        onError(null)
        return {}
    }
}
