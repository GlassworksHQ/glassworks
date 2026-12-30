/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.data.DefaultPanel
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.inUse
import dev.glassworks.web.HaPageData

/**
 * Where Home Assistant's root (`/`) leads on this page: the panel's address when its dashboard is set to Default, and a
 * link's. Home Assistant's frontend opens the user's default panel there ([DefaultPanel]), so a page goes to that panel's
 * own address, and never draws the root itself (#5594).
 *
 * What Home Assistant said last is on disk ([WarmDashboardCache.root]), so a start opens the right dashboard before it
 * says it again. Without it (the first start after an update or a sign-in) the page connects and waits for the answer.
 * When the answer has changed, a page that's still where the root led goes there, once nobody is using it: straight away
 * while nothing is drawn yet. A page somebody moved on from goes there the next time it opens the root.
 *
 * Main thread.
 */
internal class RootPanel(
    private val main: Handler,
    private val kept: () -> WarmDashboardCache?,
    private val onPanelsHa: (String) -> Boolean,
    private val page: Page,
) {
    interface Page {
        /** The address the panel is set to. */
        val start: String?
        /** Whether a dashboard, or Home Assistant's own page, is there to be replaced. */
        val drawn: Boolean
        /** The page is where [address] leads. */
        fun shows(address: String): Boolean
        /** Runs [go] now if nobody is using the page. Home Assistant's own page says so later ([idle]). */
        fun whenUnused(go: () -> Unit)
        /** Opens [address] in place of what's there. */
        fun open(address: String)
    }

    /** The Home Assistant asked last, and the panel its root opens. Null in it: not known. */
    private var known: Pair<String, String?>? = null

    /** The address that waits for the answer, as it was asked for. */
    private var waiting: String? = null

    /** Home Assistant's own page was sent to the root, and hasn't gone on from it yet ([frontend]). */
    private var sent = false

    /** The panel the root led to before it changed, while the page may still have to follow. */
    private var before: String? = null

    private val look = Runnable { follow() }

    private fun path(origin: String): String? {
        known?.takeIf { it.first == origin }?.let { return it.second }
        return kept()?.root(name(origin)).also { known = origin to it }
    }

    /** The address [url] leads to when it's the root of the panel's Home Assistant, or null: another address, or not known yet. */
    fun at(url: String): String? = if (isRoot(url)) path(OAuth.origin(url)!!)?.let { address(url, it) } else null

    private fun isRoot(url: String): Boolean = addressPath(url).isEmpty() && OAuth.origin(url) != null && onPanelsHa(url)

    /** The page opens [url]: [at]'s address if there is one. */
    fun open(url: String): String? {
        waiting = null
        sent = false
        if (!isRoot(url)) return null
        stop()
        return at(url).also { if (it == null) waiting = url }
    }

    /** The dashboard and view [url] opens, or [DefaultPanel.WAITING] for a root that isn't known yet. */
    fun route(url: String): Pair<String?, String?> =
        if (isRoot(url) && at(url) == null) DefaultPanel.WAITING to null else LovelaceParser.parseRoute(url)

    /**
     * The address for Home Assistant's own page when it opens [url]. A panel only its frontend draws leaves Vitro with no
     * connection to hear of a change on, so where the root led there, it gets the root ([connected]: Vitro has one).
     */
    fun frontend(url: String, connected: Boolean): String {
        val start = page.start?.takeIf(::isRoot) ?: return url
        sent = !connected && at(start)?.let { samePage(it, url) } == true
        return if (sent) address(url, "") else url
    }

    /**
     * Home Assistant's own page went to [url] from the root it was sent to ([frontend]): true while that's still the root,
     * which its router replaces at once, and when it led to a dashboard that isn't the one Vitro knew, which Vitro opens.
     */
    fun routed(url: String?): Boolean {
        if (!sent || url == null || FallbackReturn.inFrontendWorkflow(url)) return false
        if (isRoot(url)) return true
        val origin = OAuth.origin(url) ?: return false
        val path = addressPath(url)
        if (path.substringBefore('/') == "auth") return false
        sent = false
        val last = path(origin)
        if (!LovelaceParser.isDashboardUrl(url) || !onPanelsHa(url) || path == last || path.startsWith("$last/")) return false
        known = origin to path.substringBefore('/')
        main.post { page.start?.takeIf(::isRoot)?.let(page::open) }
        return true
    }

    /** Home Assistant said which panel the root opens ([DefaultPanel.Answer]). [warm]: its client's; [dashboard]: the one the page opens. */
    fun answered(origin: String, path: String, settled: Boolean, warm: WarmStart, dashboard: () -> String?) {
        if (settled) warm.rootPanel(path)
        val last = path(origin)
        if (last != null && !settled) return
        known = origin to path
        waiting?.takeIf { OAuth.origin(it) == origin }?.let {
            page.open(it)
            return warm.onAccessKnown(dashboard()) // Home's kept layout, which nobody could ask for before
        }
        if (last == null) return
        val from = before ?: last
        if (from == path) return stop()
        before = from
        main.removeCallbacks(look)
        // A panel that's gone for a moment (an integration reloads) isn't a new default.
        if (page.drawn) main.postDelayed(look, SETTLE_MS) else follow()
    }

    private fun follow() {
        val from = before ?: return
        val start = page.start?.takeIf(::isRoot) ?: return stop()
        main.removeCallbacks(look)
        main.postDelayed(look, LOOK_MS)
        if (page.shows(address(start, from))) page.whenUnused(::idle)
    }

    /** Nobody is using the page. */
    fun idle() {
        val from = before ?: return
        val start = page.start?.takeIf(::isRoot) ?: return stop()
        if (page.shows(address(start, from))) page.open(start)
    }

    private fun stop() {
        before = null
        main.removeCallbacks(look)
    }

    /** Another Home Assistant or sign-in, or the page ends. */
    fun forget() {
        stop()
        known = null
    }

    companion object {
        const val SETTLE_MS = 3_000L
        const val LOOK_MS = 30_000L

        /** What the answer for [origin] is kept under: two homes at one address each have their own ([HaPageData.space]). */
        fun name(origin: String): String = "$origin\u0000${HaPageData.space}"

        /** As `navigate` in HA's `hass-router-page.ts`: the root's query stays, its fragment goes. */
        private fun address(root: String, path: String): String =
            "${OAuth.origin(root)}/$path" + root.substringBefore('#').substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" }
    }
}

/** Nobody is at the dashboard, nor has its sidebar or menu open. */
internal fun VitroView.unused(): Boolean = !sidebar.open && !header.menu.open && !inUse()

/** Whether the page at [location] is where [address] starts: that view, or its dashboard's first ([landsOn] knows the native ones). */
internal fun startsAt(address: String, location: String?): Boolean =
    location != null && OAuth.origin(location) == OAuth.origin(address) && !FrontendUrls.shouldReturnOnIdle(location, address)
