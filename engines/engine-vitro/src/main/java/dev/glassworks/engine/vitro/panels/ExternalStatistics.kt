/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The names of the external statistics picked in the sources pane (`ha-target-picker-item-row`, frontend 20261125.5,
 * #3782). They have no state, only what the recorder keeps of them: the row shows that name over its integration's. One
 * HA doesn't know, or a refusal, is a target not found. One lost with HA's connection is neither: it's asked for again
 * once HA is back. Main thread; [onChange] once there's something new to show.
 */
internal class ExternalStatistics(private val ctx: VitroCardContext, private val ids: List<String>, private val onChange: () -> Unit) {
    private var known: Map<String, JSONObject>? = null
    private var titles: JSONObject? = null
    private var asked = false
    private var running = false

    private val retry = AskWhenBack(ctx)

    /** The pane is on screen. Asks until HA answered, for all of them. */
    fun load() {
        running = true
        if (asked || ids.isEmpty()) return
        asked = true
        val epoch = ctx.haConnectionEpoch()
        ctx.callWs(JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray(ids))) { ok, result, error ->
            if (!ok && AskWhenBack.isLost(error)) {
                ctx.main.post {
                    asked = false
                    if (running) retry.begin(epoch, ::load)
                }
                return@callWs
            }
            val rows = (result as? JSONArray)?.takeIf { ok }
            val found = (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }.associateBy { it.optString("statistic_id") }
            ctx.main.post {
                known = found
                onChange()
                loadTitles(found.values.mapNotNull { it.text("source") }.distinct())
            }
        }
    }

    /** The pane is gone from the screen. */
    fun stop() {
        running = false
        retry.cancel()
    }

    private fun loadTitles(domains: List<String>) {
        if (domains.isEmpty()) return
        ctx.callWs(JSONObject().put("type", "frontend/get_translations").put("category", "title")
            .put("language", HaLocale.current.language).put("integration", JSONArray(domains))) { ok, result, _ ->
            val words = (result as? JSONObject)?.takeIf { ok }?.optJSONObject("resources") ?: return@callWs
            ctx.main.post {
                titles = words
                onChange()
            }
        }
    }

    /** The name of [id] and, under it, its integration (`domainToName`); null while unknown. */
    fun display(id: String): Pair<String, String?>? {
        val m = known?.get(id) ?: return null
        val source = m.text("source")
        return (m.text("name") ?: id) to source?.let { titles?.text("component.$it.title") ?: it }
    }

    /** HA answered, and has none by this id. */
    fun isMissing(id: String): Boolean = known?.let { id !in it } ?: false
}
