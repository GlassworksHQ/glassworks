/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.PageControls
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject

/**
 * One tap on the native dashboard, sent once to the top document of the same HA view.
 * An iframe, a redirect or the previous page's port cannot run it or end its visit.
 * No action is taken from a URL, and reloading the page never repeats the tap.
 */
internal class HeaderHandoff(
    val url: String,
    private val action: HeaderAction,
    private val device: String? = null,
    val returnUrl: String = url,
) {
    private var document: PagePort? = null
    private var sentTo: PagePort? = null
    val reloadResources get() = sentTo != null && action == HeaderAction.RELOAD

    fun connect(port: PagePort) {
        if ((sentTo == null || reloadResources) && port.topLevel && port.url?.let { samePage(url, it) } == true) document = port
    }

    fun message(port: PagePort, type: String, closed: () -> Unit) {
        if (port !== document) return
        if (type == "ready" && sentTo == null) {
            sentTo = port
            port.post(JSONObject().put("type", "headerAction").put("key", action.key).putOpt("device", device)
                .putOpt("quickBarKey", action.quickBarKey))
            return
        }
        // hui-root's confirmation calls location.reload(). The replacement page can arrive
        // without a dialog-closed event. Repeated ready messages on the first port do nothing.
        val reloaded = type == "ready" && reloadResources && port !== sentTo
        if (reloaded || (type == "headerClosed" && sentTo != null)) {
            document = null
            closed()
        }
    }
}

/** A dashboard view, optionally with a dialog or header action, that HA's frontend will draw. */
internal data class FrontendVisit(
    val view: ViewConfig?,
    val decision: WebFallback.Decision,
    val action: HeaderAction? = null,
    val dialog: String? = null,
    val linkUrl: String? = null,
    val popUpOnly: Boolean = false,
    val moreInfo: MoreInfoTarget? = null,
    val device: String? = null,
) {
    /** A tap can wait while the page changes under it. One page's action opens nothing on another ([panel], [view]: their paths). */
    fun actsOn(panel: String?, view: String?): Boolean = when (action) {
        HeaderAction.EDIT_PANEL -> panel in StrategyPanels.SINGLE
        HeaderAction.EDIT_AREA -> panel == HomeDashboardStrategy.PANEL && view?.startsWith("areas-") == true
        HeaderAction.ASSIGN_AREA -> panel == HomeDashboardStrategy.PANEL && view == HomeDashboardStrategy.OTHER_DEVICES && device != null
        HeaderAction.WELCOME -> panel == HomeDashboardStrategy.PANEL
        else -> true
    }

    /** HA opens its dialog over the bare view. Only Vitro should reopen the Bubble pop-up underneath it. */
    fun headerHandoff(url: String, owner: VitroView) = action?.let {
        HeaderHandoff(url, it, device, returnUrl = url + owner.popUps.hashOn(owner.currentViewIndex))
    }

    fun target(url: String) = linkUrl ?: if (dialog == null) url else "$url${if ('?' in url) '&' else '?'}$dialog"
}

/** Home Assistant's own words for a change its page couldn't save and didn't say itself (content.js, `unsaved`), on the way back. */
internal fun VitroView.sayUnsaved(message: JSONObject) {
    message.optString("message").takeIf { it.isNotBlank() }?.let { showToast(HaToast.serviceFailure(it.take(300))) }
}

/** The address [url] of dashboard [path] in Home Assistant's frontend: a saved Home opened from [saved] put `/overview` behind it. */
internal fun homeRoute(path: String?, url: String?, saved: String?): String? =
    if (path == HomeDashboardStrategy.PANEL && saved != null && url == saved.trimEnd('/') + "/overview") saved else url

/** The sidebar and toolbar read the same live get_panels answer, including after panels_updated. */
internal fun VitroView.bindSidebar(
    client: () -> HaDashboardClient?, displayed: () -> String?, root: () -> String?, frontendAction: (HeaderAction) -> Unit,
) {
    drawnDashboard = displayed
    dashboardRoot = { "/" + (root() ?: "lovelace") }
    sidebar.panels = { client()?.panels()?.sidebar.orEmpty() }
    sidebar.frontendAction = frontendAction
    header.welcome.panels = { client()?.panels()?.sidebar }
    panelTitle = { client()?.panels()?.panelTitle(displayed()) }
    header.yamlDashboard = { client()?.panels()?.yamlDashboard(displayed()) == true }
}

/** Navigation available to this view and its More Info sheet. */
internal fun VitroView.pageControls(host: PageHost) = PageControls(
    back = { pageBack?.invoke() }, toggleMenu = { sidebar.toggle(byCard = true) }, assignArea = { header.assignArea(it) },
    quickBar = { mode ->
        when (mode) {
            "entity" -> header.invokeAction(HeaderAction.QUICKBAR_ENTITY)
            "command" -> header.invokeAction(HeaderAction.QUICKBAR_COMMAND)
            "device" -> header.invokeAction(HeaderAction.QUICKBAR_DEVICE)
            // Any other mode sends an undefined key, which HA ignores.
        }
    },
    directions = { host.openDirections },
)

internal fun VitroView.bindFrontend(
    refresh: () -> Unit,
    pageUrl: () -> String?,
    displayedDash: () -> String?,
    moveTo: (String) -> Unit,
    legacy: Boolean = false,
    open: (FrontendVisit) -> Unit,
) {
    popUps.onAddress = moveTo
    fun linkTo(view: ViewConfig) = pageUrl()?.takeIf {
        '#' in it && FrontendLinks.targetsView(it, view, dashboard, currentUserId(), displayedDash())
    }
    onWebView = { view, decision ->
        val link = linkTo(view)?.takeIf { FrontendLinks.opensPopUp(it, view) }
        open(FrontendVisit(view, decision, linkUrl = link))
    }
    onViewLink = { view ->
        val url = linkTo(view)
        val native = popUps.ask(view, url)
        if (!native && url != null && FrontendLinks.opensPopUp(url, view, IslandScripts.of(resourcesList))) {
            open(FrontendVisit(view, WebFallback.Decision(FrontendLinks.popUpReason()), linkUrl = url, popUpOnly = true))
            true
        } else false
    }
    onMoreInfoInFrontend = { view, entityId, reason, target ->
        val query = "more-info-entity-id=${java.net.URLEncoder.encode(entityId, "UTF-8")}" +
            (target.urlTab(legacy)?.let { "&more-info-view=${java.net.URLEncoder.encode(it, "UTF-8")}" } ?: "")
        if (legacy) target.fields?.clear()
        open(FrontendVisit(view, WebFallback.Decision(reason), dialog = query, moreInfo = target.takeUnless { legacy }))
    }
    header.assignArea = { device ->
        dashboard?.views?.getOrNull(currentViewIndex)?.let {
            open(FrontendVisit(it, WebFallback.Decision(HeaderAction.ASSIGN_AREA.label), action = HeaderAction.ASSIGN_AREA, device = device))
        }
    }
    header.invokeAction = action@{ item ->
        val config = dashboard ?: return@action
        // A dashboard with no views still has hui-root's dashboard-level actions.
        val view = config.views.getOrNull(currentViewIndex)
        if (item == HeaderAction.EDIT && header.isEnergyPanel) {
            val tab = when (view?.path) {
                "gas" -> "gas"
                "water" -> "water"
                "heat" -> "heat"
                else -> "electricity"
            }
            session?.navigate?.invoke("/config/energy/$tab?historyBack=1")
            return@action
        }
        when (item) {
            HeaderAction.SIDEBAR -> sidebar.toggle()
            HeaderAction.REFRESH -> refresh()
            // hui-root's _showVoiceCommandDialog uses the last pipeline without starting the mic.
            HeaderAction.ASSIST -> openAssist()
            else -> open(FrontendVisit(view, WebFallback.Decision(item.label), action = item))
        }
    }
}
