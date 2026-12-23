/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.Log
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.logCardType
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG

/** What the config predicts, including unopened views. Runtime matches and learned fallbacks can change it. */
internal class ViewRouteLog {
    @Volatile private var revision = 0
    private var pending = false

    fun invalidate(replan: Boolean = true) {
        revision++
        pending = replan
    }

    /** Main thread, after the same resource wait (or timeout) as the first build. Never retain the Android view. */
    fun onResourcesReady(host: VitroView, config: DashboardConfig) {
        if (!pending) return
        pending = false
        if (!Log.isLoggable(TAG, Log.DEBUG)) return
        val expected = revision
        val scripts = IslandScripts.of(host.resourcesList)
        val budget = host.islandBudget
        val origin = host.haOrigin()
        CompatWarmup.afterWarmup {
            for (view in config.views) {
                if (revision != expected) break
                val kind = if (view.subview) " subview" else ""
                val route = configRoute(view, scripts, budget, origin)
                if (revision != expected) break
                Log.d(TAG, "Config view ${view.index + 1}$kind $route")
            }
        }
    }
}

/** Use only structural positions, engine-known types and fixed codes. Even a fallback reason can contain private data. */
internal fun configRoute(view: ViewConfig, scripts: IslandScripts, budget: Int, origin: String?): String {
    val decision = view.webFallback ?: WebFallback.haIframeDecision(view, origin)
    if (decision != null) {
        val route = "frontend rule=${decision.rule.code}"
        val type = decision.cardType ?: return route
        return "$route ${decision.position} type=${logCardType(type)}"
    }
    val roots = CardRouter.viewRoots(view)
    var islands = 0
    for (root in roots) {
        islands += IslandBudget.islandsIn(root.card, scripts)
        if (islands > budget) {
            val type = logCardType(root.card.type)
            return "frontend rule=island-budget ${CompatChecker.position(root)} type=$type"
        }
    }
    roots.firstOrNull { BubbleFallback.find(it.card, scripts) != null }?.let {
        return "frontend rule=bubble-resource ${CompatChecker.position(it)} type=custom:bubble-card"
    }
    return "native islands=$islands"
}
