/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.util.WeakHashMap

/** What Home Assistant says a script takes (`get_services`): which decides between running it and asking for its fields. */
internal object ScriptServices {
    fun hasFields(service: JSONObject?): Boolean = (service?.optJSONObject("fields")?.length() ?: 0) > 0

    fun action(services: JSONObject?, name: String) = services?.optJSONObject("script")?.optJSONObject(name)

    /**
     * `get_services` answers by entity store (one per page), kept a minute. Only a "has fields" answer is taken from
     * it: a script reload can add fields, so "no fields", which runs the script directly, is always asked afresh.
     */
    private val kept = WeakHashMap<EntityStore, Pair<Long, JSONObject>>()
    private const val KEPT_MS = 60_000L

    /** more-info-script uses the registry's unique_id for both the form and Run, even after an entity rename. */
    fun of(ctx: VitroCardContext, entityId: String, answer: (String, JSONObject?) -> Unit) =
        service(ctx, entityId, fresh = false) { name, service, _ -> answer(name, service) }

    /**
     * [of], and whether it could be read: a script Home Assistant doesn't list has none, which is another answer than
     * no answer. [fresh]: never from what's kept, for a caller that runs the script by what its fields are now.
     */
    fun service(ctx: VitroCardContext, entityId: String, fresh: Boolean, answer: (String, JSONObject?, Boolean) -> Unit) {
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, entry, error ->
            ctx.main.post {
                val name = (entry as? JSONObject)?.text("unique_id") ?: entityId.substringAfter('.')
                // Only a missing entry lets us use the object id. A failed lookup could target another script.
                if (!ok && error?.text("code") != "not_found") answer(name, null, false)
                else read(ctx, name, fresh) { answer(name, action(it, name), it != null) }
            }
        }
    }

    fun read(ctx: VitroCardContext, name: String, fresh: Boolean = false, answer: (JSONObject?) -> Unit) {
        val cached = synchronized(kept) { kept[ctx.store] }
        if (!fresh && cached != null && System.currentTimeMillis() - cached.first < KEPT_MS && hasFields(action(cached.second, name))) {
            answer(cached.second)
            return
        }
        ctx.callWs(JSONObject().put("type", "get_services")) { ok, result, _ ->
            val services = (result as? JSONObject)?.takeIf { ok }
            if (services != null) synchronized(kept) { kept[ctx.store] = System.currentTimeMillis() to services }
            ctx.main.post { answer(services) }
        }
    }
}
