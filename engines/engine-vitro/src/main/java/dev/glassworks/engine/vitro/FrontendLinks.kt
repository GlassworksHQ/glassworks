/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroView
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

    /** Why Labs says HA's frontend shows the view while a Bubble Card pop-up is open. */
    fun popUpReason(): String = T("vitro.fallback.popUp")

    /** The raw `#…` fragment of [url], or null when absent or bare `#` (`location.hash` is empty). */
    fun fragmentOf(url: String): String? {
        val i = url.indexOf('#')
        return if (i >= 0 && i + 1 < url.length) url.substring(i) else null
    }

    /** [url] without its `#…` fragment. */
    fun withoutFragment(url: String): String = url.substringBefore('#')

    /**
     * True when [url]'s fragment opens a Bubble Card pop-up on [view] and the dashboard loads Bubble Card ([scripts]).
     * Bubble Card 3.4.3 registers each pop-up by its raw `hash` string and matches `location.hash` verbatim (leading `#`,
     * raw percent-encoding, case-sensitive; missing or empty `hash` never registers).
     */
    fun opensPopUp(url: String?, view: ViewConfig, scripts: IslandScripts): Boolean {
        val hash = url?.let(::fragmentOf) ?: return false
        if (!scripts.provides(BUBBLE_CARD)) return false
        return CardRouter.viewRoots(view).any { hasPopUp(it.card, hash) }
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

    /** Removes every query parameter in [names] from [url], keeping all other query parameters and any `#fragment`. */
    fun withoutQueryParams(url: String, vararg names: String): String {
        val hashIdx = url.indexOf('#')
        val beforeHash = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val hash = if (hashIdx >= 0) url.substring(hashIdx) else ""
        val qIdx = beforeHash.indexOf('?')
        if (qIdx < 0) return url
        val drop = names.toSet()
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

        /** `?conversation=1`: clears param and opens Assist (`hui-root.ts:794`). */
        data class Conversation(override val cleanUrl: String) : QueryLink()

        /** `?more-info-entity-id=...` (+ optional `more-info-view`): clears params and opens More Info. */
        data class MoreInfo(override val cleanUrl: String, val entityId: String, val moreInfoView: String?) : QueryLink()
    }

    /**
     * What HA's dashboard frontend opens from [url]'s parsed query parameters, or null when none match.
     * Matches HA 20261125.6 (`hui-root.ts:789-798`, `more-info-query-params.ts:20-35`): `edit=1` wins over
     * `conversation=1`; `more-info-entity-id` requires a non-empty value.
     */
    fun queryLink(url: String): QueryLink? {
        val params = queryParams(url)
        if (params.isEmpty()) return null
        if (params.firstOrNull { it.first == PARAM_EDIT }?.second == "1") {
            return QueryLink.Edit(withoutQueryParams(url, PARAM_EDIT))
        }
        if (params.firstOrNull { it.first == PARAM_CONVERSATION }?.second == "1") {
            return QueryLink.Conversation(withoutQueryParams(url, PARAM_CONVERSATION))
        }
        val entity = params.firstOrNull { it.first == PARAM_MORE_INFO }?.second?.ifEmpty { null }
        if (entity != null) {
            val tab = params.firstOrNull { it.first == PARAM_MORE_INFO_VIEW }?.second?.ifEmpty { null }
            return QueryLink.MoreInfo(withoutQueryParams(url, PARAM_MORE_INFO, PARAM_MORE_INFO_VIEW), entity, tab)
        }
        return null
    }
}

/** Per-page state for Bubble pop-up fragments and Lovelace query links while a visit is in flight. Main thread. */
internal class FrontendLinkState {
    /** Bare view URL of an open Bubble Card pop-up in HA's frontend, or null. */
    var popUpView: String? = null
    /** Bare view URL of an open `?edit=1` visit in HA's frontend (HA clears `?edit=1` on load), or null. */
    var editView: String? = null
    private var editArrived = false
    private var pending: FrontendLinks.QueryLink? = null
    private var pendingSourceUrl: String? = null

    fun clear() {
        popUpView = null
        editView = null
        editArrived = false
        pending = null
        pendingSourceUrl = null
    }

    /**
     * Classifies [url] at the start of a load. Returns the URL Vitro should record/navigate to: for `?edit=1` the
     * original URL (with [editView] armed so HA clearing `?edit=1` does not hand back), and for `?conversation=1` /
     * `?more-info-entity-id=...` the stripped URL (with [pending] armed until the target native view is ready).
     */
    fun begin(url: String, isNativeDashboard: Boolean): String {
        val link = if (isNativeDashboard) FrontendLinks.queryLink(url) else null
        if (link is FrontendLinks.QueryLink.Edit) {
            editView = link.cleanUrl
            return url
        }
        if (link != null) {
            pending = link
            pendingSourceUrl = url
            return link.cleanUrl
        }
        return url
    }

    /** True while HA's frontend is still on the view that `?edit=1` opened (after HA clears `?edit=1`). */
    fun holdsEdit(url: String): Boolean {
        val edit = editView ?: return false
        if (!samePage(edit, url)) return false
        editArrived = true
        return true
    }

    /** Clears [editView] once HA navigates away after arrival (ignoring a fresh session's initial `about:blank`). */
    fun leftEdit(url: String?) {
        val edit = editView ?: return
        if (editArrived && url != null && !samePage(edit, url)) {
            editView = null
            editArrived = false
        }
    }

    /** Bare view to return to on cold-start Back or clean up from history on hand-back. */
    val returnView: String? get() = popUpView ?: editView

    /** If a pending query link's target dashboard/view fell back to HA's frontend, hand HA the original query URL. */
    fun takeFallbackUrl(url: String): String {
        val source = pendingSourceUrl
        pending = null
        pendingSourceUrl = null
        return source ?: url
    }

    /** Runs a pending `?conversation=1` or `?more-info-entity-id=...` once the native view is ready. */
    fun deliver(view: VitroView, openAssist: () -> Unit) {
        val action = pending ?: return
        pending = null
        pendingSourceUrl = null
        when (action) {
            is FrontendLinks.QueryLink.Conversation -> openAssist()
            is FrontendLinks.QueryLink.MoreInfo -> {
                val tab = action.moreInfoView
                if (tab == null || tab == "info") view.openMoreInfo(action.entityId)
                else view.moreInfoInFrontend(action.entityId, tab, T("vitro.fallback.moreInfoTab", "tab" to tab))
            }
            is FrontendLinks.QueryLink.Edit -> Unit
        }
    }
}
