/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cardActionUrl
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.navigationPath
import org.json.JSONArray
import org.json.JSONObject

/** Direct navigation targets on this dashboard, in the order their cards appear. */
internal fun VitroView.linkedViewIndices(cfg: DashboardConfig, shown: ViewConfig): List<Int> {
    val rawPaths = LinkedHashSet<String>()
    fun walk(node: Any?) {
        when (node) {
            is JSONObject -> {
                val action = node.text("action")
                if (action == "navigate") {
                    node.text("navigation_path")?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
                } else if (node.text("type") == "area") {
                    val tap = node.optJSONObject("tap_action")?.text("action")
                    if (tap.isNullOrEmpty() || tap == "navigate") {
                        node.text("navigation_path")?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) walk(node.opt(keys.next()))
            }
            is JSONArray -> {
                for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
    }
    shown.header.card?.let { walk(it.raw) }
    shown.badges.forEach { walk(it.raw) }
    CardRouter.viewRoots(shown).forEach { walk(it.card.raw) }
    shown.footer.card?.let { walk(it.raw) }
    if (shown.subview) shown.backPath?.takeIf { it.isNotBlank() }?.let { rawPaths += it }

    val pageUrl = session?.pageUrl?.invoke()
    val result = LinkedHashSet<Int>()
    for (raw in rawPaths) {
        val resolved = navigationPath(raw, pageUrl) ?: continue
        if ('#' in resolved || '?' in resolved) continue
        val idx = sameDashboardViewIndex(cfg, resolved, pageUrl) ?: continue
        result += idx
    }
    return result.toList()
}

private fun VitroView.sameDashboardViewIndex(cfg: DashboardConfig, resolved: String, pageUrl: String?): Int? {
    val origin = haOrigin() ?: session?.haBase ?: return null
    val targetUrl = cardActionUrl(origin, resolved)?.let { sidebar.rootLeadsTo(it) ?: it } ?: return null
    if (!LovelaceParser.isDashboardUrl(targetUrl)) return null
    if (HomeDashboardStrategy.webOnly(targetUrl, session?.haConfig?.invoke())) return null
    val (targetDash, targetViewPath) = LovelaceParser.parseRoute(targetUrl)
    val currentDash = if (dashboardRoot() != null) drawnDashboard()
    else pageUrl?.let { LovelaceParser.parseRoute(it).first } ?: drawnDashboard()
    if (targetDash != currentDash) return null
    val userId = currentUserId()
    val index = cfg.viewIndex(targetViewPath, userId)
    val viewCfg = cfg.views.getOrNull(index) ?: return null
    if (!viewCfg.visibleTo(userId)) return null
    return index
}
