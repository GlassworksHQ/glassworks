/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import dev.glassworks.dashboard.DashboardPlanner
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.BubbleModules
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import org.json.JSONArray
import org.json.JSONObject

/** A picker check reads only the saved config. No engine, page, entity subscriptions or island probes. */
object VitroCompatibility : DashboardPlanner {
    override fun openingView(context: Context, origin: String, userId: String, resources: JSONArray, config: JSONObject): Int? =
        openingView(IslandBudget.forDevice(context), origin, userId, resources, config)

    internal fun openingView(budget: Int, origin: String, userId: String, resources: JSONArray, config: JSONObject): Int? {
        if (OriginalStatesStrategy.isOriginalStates(config)) return null
        val dashboard = LovelaceParser.parseDashboard(config)
        if (WebFallback.dashboardReason(dashboard) != null) return -1
        val rawViews = config.optJSONArray("views")
        if (dashboard.views.size != rawViews?.length()) return null
        val index = dashboard.viewIndex(null, userId)
        val view = dashboard.views.getOrNull(index) ?: return null
        if (!view.visibleTo(userId)) return null
        if (OriginalStatesStrategy.isOriginalStates(rawViews.optJSONObject(index))) return null
        val items = (0 until resources.length()).map { i ->
            val item = resources.optJSONObject(i) ?: return null
            val url = (item.opt("url") as? String)?.takeIf { it.isNotBlank() } ?: return null
            LovelaceResource(url, item.optString("type", "module"))
        }
        return consistentCount(items) { scripts ->
            val plan = VitroDrawing.planned(view, scripts, budget, origin) { null }
            if (plan.frontend != null) -1 else plan.islands.size
        }
    }

    private fun consistentCount(items: List<LovelaceResource>, count: (IslandScripts) -> Int): Int? {
        val result = count(IslandScripts.of(items))
        if (BubbleModules.loaded(items) && result != count(IslandScripts.of(LovelaceResourceList(items, bubbleModules = true)))) return null
        return result
    }
}
