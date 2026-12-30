/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Connection
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LightPanel
import org.json.JSONObject

/** The connection failed before HA could answer a subscription. */
internal fun subscriptionDisconnected(error: JSONObject?): Boolean = when (error?.opt("code")) {
    HaDashboardClient.DISCONNECTED, HaDashboardClient.SEND_FAILED -> true
    else -> false
}

/** A one-shot registry write can only be sent on the connection that verified the administrator. */
internal interface RegistryConnection {
    val verifiedAdmin: Boolean
    fun update(message: JSONObject, done: (ServiceCallOutcome, JSONObject?) -> Unit)
}

/**
 * What a page's session asks of its [client], the current one at the time. While there's none, a request fails at once,
 * as it does when the connection is gone, so a card never waits for an answer nobody will give.
 *
 * [onServiceCall] hears each service a card calls through [call] or [callService]: someone acted,
 * so what comes next may be the answer and is drawn at once (`StateDraws.acted`).
 */
internal class ClientRequests(
    private val client: () -> HaDashboardClient?,
    private val displayedPanel: () -> String?,
    private val onServiceCall: () -> Unit,
    private val onServiceUnavailable: (String, String) -> Unit,
) {
    /** [HaDashboardClient.callWs]. */
    fun call(msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) {
        if (msg.optString("type") == "call_service") onServiceCall()
        client()?.callWs(msg, done) ?: done(false, null, null)
    }

    /** A service call bound to a connection must not cross a reconnect or a change of user. */
    fun callService(
        domain: String, service: String, data: JSONObject?, target: JSONObject?,
        expectedConnection: Any? = null, done: (ServiceCallOutcome, JSONObject?) -> Unit,
    ) {
        onServiceCall()
        val current = client()
        // Generations are local to one client. The transport checks the generation again under its queue lock.
        val pinned = expectedConnection as? Connection
        if (current != null && (expectedConnection == null || pinned?.client === current)) {
            // The previous room can still be on screen during a reconnect or until a finger lifts.
            // Only the generated panels' room buttons (target) and desktop toggle groups (data) use this guard.
            val power = domain == "light" && (service == "turn_on" || service == "turn_off")
            val ids = if (power) (target ?: data)?.optJSONArray("entity_id") else null
            val area = power && target?.has("area_id") == true
            val room = (area || ids != null) &&
                displayedPanel().let { it == HomeDashboardStrategy.PANEL || it == LightPanel.PANEL }
            if (!room) return current.callServiceWithError(domain, service, data, target, pinned?.generation, done)
            // Even an older release's area command must stay on the connection that allowed it.
            val connection = pinned?.generation ?: current.connection
            if (connection != null && current.allowsRoomLights(connection, if (area) null else ids)) {
                return current.callServiceWithError(domain, service, data, target, connection, done)
            }
        }
        done(if (expectedConnection == null) ServiceCallOutcome.REFUSED else ServiceCallOutcome.UNKNOWN, null)
        onServiceUnavailable(domain, service)
    }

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
