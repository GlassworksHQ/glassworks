/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.i18n.Catalog
import java.net.URLDecoder

private val T = Catalog("vitro")

/**
 * Links with HA frontend behavior even on views Vitro draws: Bubble Card pop-up fragments and Lovelace query links
 * (`?edit=1`, `?conversation=1`, `?more-info-entity-id=...`) (#3456).
 */
internal object FrontendLinks {
    private const val BUBBLE_CARD = "custom:bubble-card"
    private const val POP_UP = "pop-up"
    private const val PARAM_EDIT = "edit"
    private const val PARAM_CONVERSATION = "conversation"
    private const val PARAM_MORE_INFO = "more-info-entity-id"
    private const val PARAM_MORE_INFO_VIEW = "more-info-view"
    private const val HEX = "0123456789ABCDEF"

    /**
     * Non-`info` `more-info-view` tabs recognized by HA 20261125.6 (`more-info-view.ts` &
     * `more-info-query-params.ts:32`); any other value falls back to `info` in HA.
     */
    private val NON_INFO_MORE_INFO_VIEWS = setOf("history", "settings", "related", "add_to", "details")

    /** Why Labs says HA's frontend shows the view while a Bubble Card pop-up is open. */
    fun popUpReason(): String = T("vitro.handoff.pop_up")

    /**
     * The `#…` fragment of [url] encoded with the WHATWG URL fragment percent-encode set (matching browser
     * `location.hash`), or null when absent or bare `#` (`location.hash` is empty).
     */
    fun fragmentOf(url: String): String? {
        val i = url.indexOf('#')
        if (i < 0 || i + 1 >= url.length) return null
        val bytes = url.substring(i + 1).toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size + 1).append('#')
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            if (u <= 0x1F || u > 0x7E || u == 0x20 || u == 0x22 || u == 0x3C || u == 0x3E || u == 0x60) {
                sb.append('%').append(HEX[u ushr 4]).append(HEX[u and 0x0F])
            } else {
                sb.append(u.toChar())
            }
        }
        return sb.toString()
    }

    /** [url] without its `#…` fragment. */
    fun withoutFragment(url: String): String = url.substringBefore('#')

    /**
     * True when [url]'s fragment opens a Bubble Card pop-up on [view] and the dashboard loads Bubble Card ([scripts]).
     * Bubble Card 3.4.3 registers each pop-up by its raw `hash` string and matches `location.hash` verbatim (leading `#`,
     * WHATWG fragment percent-encoding, case-sensitive; missing or empty `hash` never registers).
     */
    fun opensPopUp(url: String?, view: ViewConfig, scripts: IslandScripts): Boolean {
        val hash = url?.let(::fragmentOf) ?: return false
        if (!scripts.provides(BUBBLE_CARD)) return false
        return CardRouter.viewRoots(view).any { hasPopUp(it.card, hash) }
    }

    /**
     * Like [opensPopUp], but verifies [url] actually targets [view] on [displayedDash] so a header tab tap never
     * matches a stale fragment from the previous view. [requireScript] is false when HA is already drawing [view]
     * (e.g. an unsupported card or `BubbleFallback` for `extra_module_url` setups) so `#hash` is preserved.
     */
    fun opensPopUpForView(
        url: String?,
        view: ViewConfig,
        dashboard: DashboardConfig?,
        userId: String?,
        displayedDash: String?,
        scripts: IslandScripts,
        requireScript: Boolean = true,
    ): Boolean {
        val u = url ?: return false
        if (!LovelaceParser.isDashboardUrl(u)) return false
        val (dash, viewPath) = LovelaceParser.parseRoute(u)
        if (dash != displayedDash) return false
        val target = dashboard?.views?.getOrNull(dashboard.viewIndex(viewPath, userId)) ?: return false
        if (target.index != view.index) return false
        val hash = fragmentOf(u) ?: return false
        if (requireScript && !scripts.provides(BUBBLE_CARD)) return false
        return CardRouter.viewRoots(view).any { hasPopUp(it.card, hash) }
    }

    /**
     * All raw Bubble Card pop-up `hash` strings declared on [view] when Bubble Card is loaded ([scripts]).
     * Baked into island pages so plain `<a href="#popup">` links route to Vitro while in-card anchors stay local.
     */
    fun popUpHashes(view: ViewConfig, scripts: IslandScripts): Set<String> {
        if (!scripts.provides(BUBBLE_CARD)) return emptySet()
        val out = LinkedHashSet<String>()
        fun walk(card: CardConfig) {
            if (card.type == BUBBLE_CARD && (card.raw.opt("card_type") as? String) == POP_UP) {
                val h = card.raw.opt("hash") as? String
                if (h != null && h.startsWith('#') && h.length > 1) out += h
            }
            for (child in CardRouter.producedCards(card)) walk(child.value)
        }
        for (root in CardRouter.viewRoots(view)) walk(root.card)
        return out
    }

    private fun hasPopUp(card: CardConfig, hash: String): Boolean {
        if (card.type == BUBBLE_CARD &&
            (card.raw.opt("card_type") as? String) == POP_UP &&
            (card.raw.opt("hash") as? String) == hash
        ) return true
        return CardRouter.producedCards(card).any { hasPopUp(it.value, hash) }
    }

    /**
     * Parsed query parameters of [url] in order (`application/x-www-form-urlencoded`, as `URLSearchParams` reads them).
     * Empty when [url] has no query string.
     */
    fun queryParams(url: String): List<Pair<String, String>> {
        val beforeHash = url.substringBefore('#')
        val q = beforeHash.indexOf('?')
        if (q < 0 || q + 1 >= beforeHash.length) return emptyList()
        return beforeHash.substring(q + 1).split('&').mapNotNull { part ->
            if (part.isEmpty()) return@mapNotNull null
            val eq = part.indexOf('=')
            val key = decodeQuery(if (eq < 0) part else part.substring(0, eq))
            val value = if (eq < 0) "" else decodeQuery(part.substring(eq + 1))
            key to value
        }
    }

    private fun decodeQuery(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** True when [url] carries `edit=1` as a parsed query parameter. */
    fun hasEditParam(url: String): Boolean = queryParams(url).firstOrNull { it.first == PARAM_EDIT }?.second == "1"

    /** True when [url] is HA's dashboard unused-entities route (`/<dash>/hass-unused-entities`, `hui-root.ts:1082`). */
    fun isUnusedEntitiesUrl(url: String): Boolean {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty().trim('/')
        if (path.substringAfter('/', "").substringBefore('/') != "hass-unused-entities") return false
        val origin = OAuth.origin(url) ?: return false
        return LovelaceParser.isDashboardUrl("$origin/${path.substringBefore('/')}")
    }

    /**
     * True when [url] opens a view of the dashboard on screen that Vitro sends to HA's frontend (a strategy, a card
     * or row it doesn't draw: [WebFallback], or a Bubble Card pop-up fragment).
     */
    fun isWebView(url: String, view: VitroView, displayed: Pair<String?, String?>?, userId: String?): Boolean =
        displayed == (OAuth.origin(url) to LovelaceParser.parseRoute(url).first) && view.leavesToFrontend(url, userId)

    /**
     * Whether HA allows `?edit=1` to open the dashboard editor for [url]: HA 20261125.6 (`hui-root.ts:791`) requires
     * `user.is_admin && lovelace.mode === "storage"`. Defaults to true while user or panels are not yet known.
     */
    fun canEdit(url: String, currentOrigin: String?, client: HaDashboardClient?): Boolean {
        val c = client?.takeIf { OAuth.origin(url) == currentOrigin } ?: return true
        if (c.currentUser.takeIf { it.has("is_admin") }?.optBoolean("is_admin") == false) return false
        if (c.panels()?.yamlDashboard(LovelaceParser.parseRoute(url).first) == true) return false
        return true
    }

    /** Removes every query parameter in [names] from [url], keeping all other query parameters and any `#fragment`. */
    fun withoutQueryParams(url: String, vararg names: String): String = withoutQueryParams(url, names.toSet())

    private fun withoutQueryParams(url: String, drop: Set<String>): String {
        val hashIdx = url.indexOf('#')
        val beforeHash = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val hash = if (hashIdx >= 0) url.substring(hashIdx) else ""
        val qIdx = beforeHash.indexOf('?')
        if (qIdx < 0) return url
        val kept = beforeHash.substring(qIdx + 1).split('&').filter { part ->
            if (part.isEmpty()) return@filter false
            val eq = part.indexOf('=')
            decodeQuery(if (eq < 0) part else part.substring(0, eq)) !in drop
        }
        val base = beforeHash.substring(0, qIdx)
        return if (kept.isEmpty()) base + hash else "$base?${kept.joinToString("&")}$hash"
    }

    sealed class QueryLink {
        abstract val cleanUrl: String

        /** `?edit=1`: opens HA's dashboard editor (`hui-root.ts:789`). */
        data class Edit(override val cleanUrl: String) : QueryLink()

        /**
         * Native query actions stripped from the URL on load: `?conversation=1` (`hui-root.ts:794`) and/or
         * `?more-info-entity-id=...` (`more-info-query-params.ts:20-35`). Also carries a stripped-only `?edit=1`
         * when the user is non-admin or the dashboard is YAML mode (`hasAction == false`).
         */
        data class Actions(
            override val cleanUrl: String,
            val conversation: Boolean = false,
            val moreInfoEntityId: String? = null,
            val moreInfoView: String? = null,
        ) : QueryLink() {
            val hasAction: Boolean get() = conversation || moreInfoEntityId != null
        }
    }

    /**
     * What HA's dashboard frontend opens from [url]'s parsed query parameters, or null when none match.
     * Matches HA 20261125.6 (`hui-root.ts:789-798`, `more-info-query-params.ts:20-35`): `edit=1` wins over
     * `conversation=1`; `more-info-entity-id` runs independently and requires a non-empty value; unknown
     * `more-info-view` values map to `info` (null).
     */
    fun queryLink(url: String, canEdit: Boolean = true): QueryLink? {
        val params = queryParams(url)
        if (params.isEmpty()) return null
        val hasEdit = params.firstOrNull { it.first == PARAM_EDIT }?.second == "1"
        if (hasEdit && canEdit) return QueryLink.Edit(withoutQueryParams(url, PARAM_EDIT))
        val conversation = !hasEdit && params.firstOrNull { it.first == PARAM_CONVERSATION }?.second == "1"
        val entity = params.firstOrNull { it.first == PARAM_MORE_INFO }?.second?.ifEmpty { null }
        val tab = if (entity != null) {
            params.firstOrNull { it.first == PARAM_MORE_INFO_VIEW }?.second?.ifEmpty { null }
                ?.takeIf { it in NON_INFO_MORE_INFO_VIEWS }
        } else {
            null
        }
        if (!hasEdit && !conversation && entity == null) return null
        val drop = HashSet<String>(4)
        if (hasEdit) drop += PARAM_EDIT
        if (conversation) drop += PARAM_CONVERSATION
        if (entity != null) {
            drop += PARAM_MORE_INFO
            drop += PARAM_MORE_INFO_VIEW
        }
        return QueryLink.Actions(withoutQueryParams(url, drop), conversation, entity, tab)
    }
}

/** Per-page state for Bubble pop-up fragments and Lovelace query links while a visit is in flight. Main thread. */
internal class FrontendLinkState(private val main: Handler) {
    /** Bare view URL of an open Bubble Card pop-up in HA's frontend, or null. */
    var popUpView: String? = null

    /** Bare view URL of an open `?edit=1` visit in HA's frontend, or null. */
    var editView: String? = null
    private var editOrigin: String? = null
    private var editDash: String? = null
    private var editArrived = false
    private var editBarePending = false
    /** True only when [begin] opened this edit from an `?edit=1` link (so Back skips the edit visit). */
    private var editFromLink = false
    private var editFallbackTimer: Runnable? = null

    /** Set when an edit visit exits so `handBack` / `finishEdit` cleans history for link-opened edits. */
    private var editClosedView: String? = null
    private var editClosedFromLink = false

    private var pending: FrontendLinks.QueryLink.Actions? = null
    private var pendingSourceUrl: String? = null
    private var pendingTargetUrl: String? = null
    private var deliveryGeneration = 0

    fun clear() {
        popUpView = null
        clearEdit()
        clearPending()
    }

    /** Drops any armed `?conversation=1` / `?more-info-entity-id=...` (e.g. when the user switches header tabs). */
    fun clearPending() {
        deliveryGeneration++
        pending = null
        pendingSourceUrl = null
        pendingTargetUrl = null
    }

    private fun cancelEditTimer() {
        editFallbackTimer?.let(main::removeCallbacks)
        editFallbackTimer = null
    }

    private fun armEditTimer(onNoHelperIdle: () -> Unit) {
        cancelEditTimer()
        val task = Runnable {
            editFallbackTimer = null
            onNoHelperIdle()
        }
        editFallbackTimer = task
        main.postDelayed(task, NO_HELPER_IDLE_MS)
    }

    private fun clearEdit() {
        cancelEditTimer()
        editView = null
        editOrigin = null
        editDash = null
        editArrived = false
        editBarePending = false
        editFromLink = false
        editClosedView = null
        editClosedFromLink = false
    }

    /**
     * Returns [currentUrl] as it should be pushed to Back history before a new load, or null when the page is leaving
     * a link-opened edit visit, frontend More Info dialog, or auth callback that Back must never reopen. When leaving
     * an open pop-up-only visit for another view, returns the pop-up's plain view (unless [previousHistory] already
     * lands on it) so Back returns to the plain view instead of skipping it or reopening the pop-up. For a dashboard
     * view HA draws anyway, strips transient pop-up fragments and query actions so Back returns to the plain view.
     */
    fun urlForHistory(
        currentUrl: String?,
        fromFallback: Boolean = false,
        dialogOpen: Boolean = false,
        previousHistory: String? = null,
        sameView: (String, String) -> Boolean = ::samePage,
    ): String? {
        if (currentUrl == null) return null
        if (editFromLink || editClosedFromLink || dialogOpen) return null
        popUpView?.let { popUp -> return popUp.takeUnless { previousHistory != null && sameView(it, previousHistory) } }
        if (FrontendLinks.queryParams(currentUrl).any { it.first == "auth_callback" }) return null
        if (LovelaceParser.isDashboardUrl(currentUrl)) {
            val clean = FrontendLinks.withoutQueryParams(
                currentUrl, "edit", "conversation", "more-info-entity-id", "more-info-view",
            )
            return if (fromFallback) FrontendLinks.withoutFragment(clean) else clean
        }
        if (FallbackReturn.inFrontendWorkflow(currentUrl)) return null
        return currentUrl
    }

    /**
     * True when handing back to [url] should not push [currentUrl] to Back: closing a dialog or link-opened edit
     * visit, returning to an open pop-up's own view, or returning from an edit visit to the same view it started on.
     */
    fun clearsHistoryOnHandBack(
        url: String,
        closedView: String?,
        currentUrl: String?,
        sameView: (String, String) -> Boolean,
    ): Boolean = closedView != null || editFromLink || editClosedFromLink ||
        popUpView?.let { sameView(url, it) } == true ||
        (editClosedView != null && currentUrl != null && sameView(url, currentUrl))

    /**
     * Moves an armed native query action's target along when [VitroView.onViewSelected] canonicalizes the view URL
     * (e.g. `/wall-test` or `/wall-test/0` -> `/wall-test/start`) so a sign-in retry or restart still matches it.
     */
    fun followSelectedView(url: String, sameView: (String, String) -> Boolean) {
        val prev = pendingTargetUrl ?: return
        if (pending == null || samePage(url, prev) || !sameView(url, prev)) return
        pendingTargetUrl = url
        val q = pendingSourceUrl?.substringBefore('#')?.substringAfter('?', "")?.takeIf { it.isNotEmpty() }
        if (q != null) pendingSourceUrl = "${url.substringBefore('#').substringBefore('?')}?$q"
    }

    /**
     * Classifies [url] at the start of a load. When [keepPending] is true (Overview -> Home redirect, sign-in retry,
     * restart) an armed native query action survives only if [url] still targets the same page (or Overview's Home
     * panel redirect); it never moves to another tab.
     */
    fun begin(url: String, isNativeDashboard: Boolean, canEdit: Boolean = true, keepPending: Boolean = false): String {
        popUpView = null
        clearEdit()
        if (keepPending && pending != null) {
            val prev = pendingTargetUrl
            val sameTarget = prev != null &&
                (samePage(url, prev) || HomeDashboardStrategy.sentHome(prev)?.let { samePage(url, it) } == true)
            if (sameTarget) {
                pendingTargetUrl = url
                val q = pendingSourceUrl?.substringBefore('#')?.substringAfter('?', "")?.takeIf { it.isNotEmpty() }
                if (q != null) pendingSourceUrl = "${url.substringBefore('#').substringBefore('?')}?$q"
                return url
            }
        }
        clearPending()
        val link = if (isNativeDashboard) FrontendLinks.queryLink(url, canEdit) else null
        if (link is FrontendLinks.QueryLink.Edit) {
            editView = link.cleanUrl
            editOrigin = OAuth.origin(link.cleanUrl)
            editDash = LovelaceParser.parseRoute(link.cleanUrl).first
            editFromLink = true
            return url
        }
        if (link is FrontendLinks.QueryLink.Actions) {
            if (link.hasAction) {
                pending = link
                pendingSourceUrl = url
                pendingTargetUrl = link.cleanUrl
            }
            return link.cleanUrl
        }
        return url
    }

    private fun isSameEditDashboard(url: String): Boolean =
        editOrigin != null && OAuth.origin(url)?.let { VitroCardContext.sameOrigin(it, editOrigin) } == true &&
            (LovelaceParser.isDashboardUrl(url) || FrontendLinks.isUnusedEntitiesUrl(url)) &&
            LovelaceParser.parseRoute(url).first == editDash

    private fun closeEdit(lastView: String) {
        cancelEditTimer()
        editClosedView = lastView
        editClosedFromLink = editFromLink
        editView = null
        editOrigin = null
        editDash = null
        editArrived = false
        editBarePending = false
        editFromLink = false
    }

    /**
     * Tracks an `?edit=1` visit on HA's page (`hui-root.ts:789`, `ha-panel-lovelace.ts:526`).
     * HA strips and restores `?edit=1` on every `location-changed` during editing (switching view tabs including views
     * HA draws, filling in a root link's view, closing the raw config editor, reloading, returning from unused
     * entities or another panel, or redirecting `/?edit=1` to the default dashboard), so any dashboard address with
     * `edit=1` (outside whole-dashboard web panels) starts or resumes the visit and a bare URL on that dashboard waits
     * for the page helper (`whenIdle`) to confirm editing ended, falling back to a short timer only when no helper is
     * connected.
     */
    fun holdsEdit(
        url: String,
        proxyOrigin: String?,
        isWholeWebDashboard: (String) -> Boolean,
        trip: HandoffTrip,
        onNoHelperIdle: () -> Unit,
    ): Boolean {
        if (url == "about:blank") return false
        val origin = OAuth.origin(url)
        val bare = FrontendLinks.withoutQueryParams(url, "edit")
        if (origin != null && VitroCardContext.sameOrigin(origin, proxyOrigin) &&
            LovelaceParser.isDashboardUrl(url) && FrontendLinks.hasEditParam(url) && !isWholeWebDashboard(bare)
        ) {
            if (editView == null) editFromLink = false
            cancelEditTimer()
            editClosedView = null
            editClosedFromLink = false
            editView = bare
            editOrigin = origin
            editDash = LovelaceParser.parseRoute(bare).first
            editArrived = true
            editBarePending = false
            return true
        }
        val edit = editView ?: return false
        if (isSameEditDashboard(url)) {
            if (FrontendLinks.isUnusedEntitiesUrl(url)) {
                editArrived = true
                editBarePending = false
                cancelEditTimer()
                return true
            }
            if (FallbackReturn.inFrontendWorkflow(url)) {
                closeEdit(edit)
                return false
            }
            editArrived = true
            editView = bare
            editBarePending = true
            if (trip.hasDocument) {
                cancelEditTimer()
                trip.askWhenIdle()
            } else {
                armEditTimer(onNoHelperIdle)
            }
            return true
        }
        if (editArrived) {
            closeEdit(edit)
            return false
        }
        return false
    }

    /** Helper connected during an `?edit=1` visit: cancel any no-helper timer and ask `whenIdle` if already bare. */
    fun onEditConnected(trip: HandoffTrip) {
        if (editView == null || !trip.hasDocument) return
        cancelEditTimer()
        if (editBarePending) trip.askWhenIdle()
    }

    /** Fallback document reached `ready`: ask `whenIdle` so Done, non-admin/YAML strips, and YAML editor close resolve. */
    fun onEditReady(trip: HandoffTrip): Boolean {
        if (editView == null) return false
        cancelEditTimer()
        trip.askWhenIdle()
        return true
    }

    /**
     * Closes an active `?edit=1` visit once HA's page reports `frontendIdle` (or the no-helper timer fires).
     * Returns the bare view URL to handle, or null if no edit visit is active or [location] still carries `?edit=1`.
     */
    fun finishEditIfIdle(location: String?): String? {
        val edit = editView ?: return null
        val url = location ?: edit
        if (!isSameEditDashboard(url) || FrontendLinks.isUnusedEntitiesUrl(url) || FallbackReturn.inFrontendWorkflow(url)) return null
        closeEdit(url)
        return url
    }

    /** Closes an `?edit=1` visit started before user/panels were known once HA confirms it cannot be edited. */
    fun closeIfCannotEdit(currentOrigin: String?, client: HaDashboardClient?): String? {
        val edit = editView ?: return null
        if (FrontendLinks.canEdit(edit, currentOrigin, client)) return null
        closeEdit(edit)
        return edit
    }

    /**
     * Consumes a closed edit visit after a non-hand-back navigation (e.g. leaving the editor for `/energy`).
     * Returns true only when the closed edit was opened from an `?edit=1` link so `currentUrl` is cleared.
     */
    fun consumeClosedEdit(): Boolean {
        if (editClosedView == null) return false
        val fromLink = editClosedFromLink
        editClosedView = null
        editClosedFromLink = false
        return fromLink
    }

    /** Bare view to return to on cold-start Back or clean up from history on hand-back. */
    val returnView: String? get() = popUpView ?: (editView ?: editClosedView).takeIf { editFromLink || editClosedFromLink }

    /** If a pending query link's target dashboard/view fell back to HA's frontend, hand HA the original query URL. */
    fun takeFallbackUrl(url: String): String {
        val source = pendingSourceUrl
        clearPending()
        return source ?: url
    }

    private companion object {
        /** Fallback wait before ending a bare-URL `?edit=1` visit only when no helper port is connected. */
        const val NO_HELPER_IDLE_MS = 2_000L
    }

    /**
     * Runs a pending `?conversation=1` and/or `?more-info-entity-id=...` once the target native dashboard and view
     * are actually on screen. Does not consume [pending] if [displayed] / [view] still belong to a previous route.
     */
    fun deliver(
        view: VitroView,
        displayed: Pair<String?, String?>?,
        userId: String?,
        isNative: () -> Boolean,
        openInFrontend: (url: String, reason: String) -> Unit,
        openAssist: () -> Unit,
    ) {
        val action = pending ?: return
        val target = pendingTargetUrl ?: return
        val (dash, viewPath) = LovelaceParser.parseRoute(target)
        if (displayed != (OAuth.origin(target) to dash)) return
        val cfg = view.dashboard ?: return
        if (cfg.views.isNotEmpty() && cfg.viewIndex(viewPath, userId) != view.currentViewIndex) return

        val source = pendingSourceUrl
        val gen = ++deliveryGeneration
        pending = null
        pendingSourceUrl = null
        pendingTargetUrl = null

        val entityId = action.moreInfoEntityId
        if (entityId == null) {
            if (action.conversation && isNative()) openAssist()
            return
        }
        val tab = action.moreInfoView
        if (tab != null) {
            val reason = T("vitro.handoff.page_tab", "tab" to tab)
            // If More Info hands off to HA while `?conversation=1` was also present, forward both params to HA.
            if (action.conversation) pendingSourceUrl = source
            val handedOff = try {
                view.moreInfoInFrontend(entityId, tab, reason)
            } finally {
                if (pendingSourceUrl == source) pendingSourceUrl = null
            }
            if (!handedOff) openInFrontend(source ?: target, reason)
            return
        }
        view.openMoreInfo(entityId, null) { toFrontend, open ->
            if (gen != deliveryGeneration) return@openMoreInfo
            if (toFrontend) {
                if (action.conversation) pendingSourceUrl = source
                try {
                    open()
                } finally {
                    if (pendingSourceUrl == source) pendingSourceUrl = null
                }
            } else {
                open()
                if (gen == deliveryGeneration && action.conversation && isNative()) openAssist()
            }
        }
    }
}
