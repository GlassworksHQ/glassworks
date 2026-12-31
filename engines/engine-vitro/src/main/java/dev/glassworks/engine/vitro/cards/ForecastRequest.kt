/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject

/**
 * January's `_subscribeForecastEvents`: one `weather/subscribe_forecast` at a time, whose every answer counts, an empty one and a
 * refusal too. One that doesn't know the entity is asked again after two seconds, or once the entity is there; while Home
 * Assistant starts, the client does that itself (`HaDashboardClient.hold`). A card that shows or comes back asks anew. Main thread.
 */
internal class ForecastRequest(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val type: String,
    /** A request goes out: until its answer there may be something to wait for. */
    private val asking: () -> Unit,
    /** The days, or null for a refusal. */
    private val answer: (List<ForecastDay>?) -> Unit,
) {
    private var current: Any? = null
    private var end: (() -> Unit)? = null

    /** Refused, and its entity isn't there: asked again once it is. */
    private var needsEntity = false
    private val again = Runnable { if (ctx.store[entityId] == null) needsEntity = true else ask() }

    /** Asks while the card shows ([VitroCardContext.whileShown]), until the handle this returns is called. */
    fun follow(): () -> Unit = ctx.whileShown.hold {
        ask()
        return@hold ::stop
    }

    fun entityCame() {
        if (needsEntity) ask()
    }

    private fun ask() {
        stop()
        val mine = Any()
        current = mine
        asking()
        // A request that was replaced may still answer.
        fun own(run: () -> Unit) = ctx.main.post { if (current === mine) run() }
        val message = JSONObject().put("type", "weather/subscribe_forecast").put("entity_id", entityId).put("forecast_type", type)
        end = ctx.subscribeWs(message, { event -> own { answer(ForecastDay.parseList(event.optJSONArray("forecast"))) } }, { error ->
            own {
                answer(null)
                if (error?.opt("code") == "invalid_entity_id") ctx.main.postDelayed(again, RETRY_MS)
            }
        })
    }

    private fun stop() {
        current = null
        needsEntity = false
        ctx.main.removeCallbacks(again)
        end?.invoke()
        end = null
    }

    private companion object {
        const val RETRY_MS = 2_000L
    }
}
