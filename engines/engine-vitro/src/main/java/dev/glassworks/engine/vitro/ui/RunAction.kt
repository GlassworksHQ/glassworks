/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.navigationPath

/** After confirmation. A protected island can report success only when a local action ran or HA accepted a call. */
internal fun VitroCardContext.runAction(action: ActionConfig, defaultEntityId: String?, onResult: ((Boolean) -> Unit)? = null) {
    if (HomeDashboardStrategy.requiresAdmin(action, pageUrl()) && !session.haUser().optBoolean("is_admin")) {
        onResult?.invoke(false)
        return
    }
    // HA's handleAction tells in a toast when an action has nothing to act on.
    fun missing(key: String) {
        showToast(HaToast(HaText.ui(key)))
        onResult?.invoke(false)
    }
    when (action.action) {
        "none" -> Unit
        "toggle" -> defaultEntityId?.let(::toggleEntity) ?: missing("ui.panel.lovelace.cards.actions.no_entity_toggle")
        "assist" -> {
            scope.beside?.opens?.invoke(CardScope.Opens.ASSIST)
            session.openAssist(action.startListening, action.pipelineId)
            onResult?.invoke(true)
        }
        // HA's handleAction: the action's own `entity`, else the card's.
        "more-info" -> (action.entity ?: defaultEntityId)?.let(openMoreInfo)?.also { onResult?.invoke(true) }
            ?: missing("ui.panel.lovelace.cards.actions.no_entity_more_info")
        "navigate" -> action.navigationPath?.let { navigationPath(it, pageUrl()) }
            ?.let(if (action.replace) navigateReplace else navigate)?.also { onResult?.invoke(true) }
            ?: missing("ui.panel.lovelace.cards.actions.no_navigation_path")
        "call-service", "perform-action" -> {
            val svc = action.service?.takeIf { it.isNotEmpty() } ?: return missing("ui.panel.lovelace.cards.actions.no_action")
            val domain = svc.substringBefore('.', "")
            val name = svc.substringAfter('.', "")
            if (domain.isNotEmpty() && name.isNotEmpty()) {
                if (onResult == null) callService(domain, name, action.serviceData, action.target)
                else callServiceThen(domain, name, action.serviceData, action.target, onResult)
            } else onResult?.invoke(false)
        }
        "url" -> action.urlPath?.takeIf { it.isNotEmpty() }?.let { navigate(navigationPath(it, pageUrl()) ?: it) }
            ?.also { onResult?.invoke(true) }
            ?: missing("ui.panel.lovelace.cards.actions.no_url")
        // The Home panel's own events go to HA's frontend (#1728); any other `fire-dom-event` has no listener here.
        "fire-dom-event" -> HomeDashboardStrategy.assigns(action, pageUrl())?.let { assignArea(it) }
            ?: HomeDashboardStrategy.eventPath(action.homePanelEvent, pageUrl())?.let(navigate)
    }
}

/** HA's own dialog for the area of [deviceId], over its page ([PageControls]). Over the screensaver the tap only closes that. */
private fun VitroCardContext.assignArea(deviceId: String) {
    val open = if (scope.lookOnly) scope.wakes else scope.telling(CardScope.Opens.ADDRESS) { device: String -> session.page?.assignArea?.invoke(device) }
    open(deviceId)
}
