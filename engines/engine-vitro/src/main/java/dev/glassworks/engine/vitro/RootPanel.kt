/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.data.DefaultPanel
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.FieldAboveKeyboard
import dev.glassworks.engine.vitro.ui.TapElsewhere
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.inUse
import dev.glassworks.web.HaPageData
import org.json.JSONObject

/**
 * Where Home Assistant's root (`/`) leads on this page: the panel's address when its dashboard is set to Default, and a
 * link's. Home Assistant's frontend opens the user's default panel there ([DefaultPanel]), so a page goes to that panel's
 * own address, and never draws the root itself (#5594).
 *
 * What Home Assistant said last is on disk ([WarmDashboardCache.root]), so a start opens the right dashboard before it
 * says it again. Without it (the first start after an update or a sign-in) the page connects and waits for the answer.
 *
 * When the answer changes, the page follows at that moment or not at all: only if it's still where the root led, and
 * nobody touched it for [ALONE_MS] (a start that opened the kept answer needs only nobody on it from then on). Otherwise the new
 * one is for the next time the root is opened: Home, the return when idle, a start. A default panel that's gone never
 * moves an open page by itself: an integration may only be reloading. A dashboard confirmed missing or refused
 * to the user is different ([removed]).
 *
 * Main thread.
 */
internal class RootPanel(
    private val main: Handler,
    private val kept: () -> WarmDashboardCache?,
    private val onPanelsHa: (String) -> Boolean,
    private val touches: TouchedFrame,
    private val page: Page,
) {
    interface Page {
        /** The address the panel is set to. */
        val start: String?
        /** Whether a dashboard, or Home Assistant's own page, is there to be replaced. */
        val drawn: Boolean
        /** The page is where [address] leads. */
        fun shows(address: String): Boolean
        /** The address of the view that [address], a dashboard, opens on, when the page knows its views. */
        fun startView(address: String): String?
        /** Runs [go] now if nothing of anybody's is open. Home Assistant's own page says so a moment later ([idle]). */
        fun whenUnused(go: () -> Unit)
        /** Opens [address] in place of what's there. */
        fun open(address: String)
    }

    /** The Home Assistant asked last, and the panel its root opens. Null in it: not known. */
    private var known: Pair<String, String?>? = null

    /** What the root opens while the default panel ([known]) is gone. */
    private var instead: Pair<String, String>? = null

    /** The address that waits for the answer, as it was asked for. */
    private var waiting: String? = null

    /** The address the root just led to, which the page opens next. */
    private var leading: String? = null

    /** The page opened [leading], not the same address for a link. */
    private var led = false

    /** Home Assistant's own page was sent to the root, and hasn't gone on from it yet ([frontend]). */
    private var sent = false

    /** HA's recovery card is in front in place of a dashboard that couldn't open. */
    private var recovering = false

    fun serverState(config: JSONObject) {
        if (recovering && config.optString("state") == "RUNNING" && !config.optBoolean("recovery_mode")) {
            page.start?.let(page::open)
        }
    }

    /** No answer yet for the sign-in this page has: the one that corrects a start. */
    private var first = true

    /** The panel to leave, while Home Assistant's page is asked whether something is open in it. */
    private var leaving: String? = null

    /** Nobody may have touched the page after this for it to leave (as [SystemClock.elapsedRealtime]). */
    private var untouchedSince = 0L
    private val tooLate = Runnable { leaving = null }

    private var warm: WarmStart? = null

    private fun path(origin: String): String? {
        known?.takeIf { it.first == origin }?.let { return it.second }
        return kept()?.root(name(origin)).also { known = origin to it }
    }

    /** The address [url] leads to when it's the root of the panel's Home Assistant, or null: another address, or not known yet. */
    fun at(url: String): String? {
        if (!isRoot(url)) return null
        val origin = OAuth.origin(url)!!
        return (instead?.takeIf { it.first == origin }?.second ?: path(origin))?.let { address(url, it) }
    }

    /**
     * Where the app starts at [url] by now ([dev.glassworks.engine.Page.startOf]): the view that opens, or the dashboard
     * alone when only Home Assistant knows its views. A default that's only gone is no reason to leave its first view.
     */
    fun startOf(url: String): String? {
        if (!isRoot(url)) return null
        val default = address(url, path(OAuth.origin(url)!!) ?: return null)
        val there = if (page.shows(default)) default else at(url) ?: return null
        return page.startView(there) ?: there
    }

    private fun isRoot(url: String): Boolean = addressPath(url).isEmpty() && OAuth.origin(url) != null && onPanelsHa(url)

    /** The page opens [url]: [at]'s address if there is one. */
    fun open(url: String): String? {
        // A view change or pop-up on the same dashboard keeps the original deadline, even via the root.
        removal?.let { pending ->
            if (!pending.active() || OAuth.origin(url) != OAuth.origin(pending.root) ||
                LovelaceParser.parseRoute(at(url) ?: url).first != pending.path) cancelRemoval()
        }
        recovering = false
        waiting = null
        sent = false
        led = leading == url
        leading = null
        if (!isRoot(url)) return null
        stay()
        // Still gone when the root is opened again: that's the answer now, until it's back.
        instead?.takeIf { it.first == OAuth.origin(url) }?.let {
            known = it
            instead = null
            warm?.rootPanel(it.second)
        }
        return at(url).also { if (it == null) waiting = url else leading = it }
    }

    /** The dashboard and view [url] opens, or [DefaultPanel.WAITING] for a root that isn't known yet. */
    fun route(url: String): Pair<String?, String?> =
        if (isRoot(url) && at(url) == null) DefaultPanel.WAITING to null else LovelaceParser.parseRoute(url)

    /**
     * The address for Home Assistant's own page when it opens [url]. A panel only its frontend draws leaves Vitro with no
     * connection to hear of a change on, so where the root led there, it gets the root ([connected]: Vitro has one).
     */
    fun frontend(url: String, connected: Boolean): String {
        val toRoot = !connected && led
        // Where Home Assistant's editor or a dialog leads from there says nothing of the root.
        sent = toRoot && !FallbackReturn.inFrontendWorkflow(url)
        return if (toRoot) address(url, "") else url
    }

    /**
     * HA's partial-panel-resolver replaces an unknown route with the user's default. A browser loading the
     * missing address directly gets a bare 404 before that router even runs. Open the root instead, handing
     * the root itself to HA if we have no usable destination. Keep an open dialog until its owner is done.
     */
    fun removed(url: String, path: String, client: HaDashboardClient, drawn: Boolean, current: () -> Boolean, leave: (String?) -> Unit) {
        val connection = client.connection ?: return
        if (!drawn && client.haConfig.optBoolean("recovery_mode")) {
            recovering = true
            return leave(address(url, ""))
        }
        val pending = removal
        if (pending != null && pending.path == path && pending.client === client && pending.connection == connection) {
            if (pending.stage == Stage.CHECKING) pending.confirmed()
            return
        }
        cancelRemoval()
        val check = Removal(address(url, ""), path, client, connection, current, leave)
        removal = check
        if (drawn) main.postDelayed(check, GRACE_MS) else check.confirmed()
    }

    private var removal: Removal? = null

    init { touches.onDetach = ::cancelRemoval }

    fun cancelRemoval() {
        removal?.let { main.removeCallbacks(it) }
        removal = null
    }

    fun unavailable(client: HaDashboardClient?, path: String) = HaPanels.namedDashboard(path) &&
        (client?.haConfig?.optBoolean("recovery_mode") == true ||
            client?.accessKnown() == true && client.panels()?.components?.containsKey(path) == false)

    private var admin = false

    /**
     * A demotion takes effect with get_panels, even if lovelace/config hasn't answered yet or its
     * refusal already started the grace period. An integration reload leaves the user's role alone.
     */
    fun panelsChanged(client: HaDashboardClient?, displayed: String?, revoked: (String) -> Unit) {
        val panels = client?.takeIf { it.accessKnown() }?.panels()
        if (panels != null) {
            val now = client.currentUser.opt("is_admin") as? Boolean
            val demoted = admin && now == false
            if (now != null) admin = now
            if (demoted && displayed != null && HaPanels.namedDashboard(displayed) && panels.panel(displayed) == null) {
                cancelRemoval()
                return revoked(displayed)
            }
        }
        // An integration can register the panel again without a lovelace_updated event.
        val pending = removal ?: return
        if (!pending.active()) return cancelRemoval()
        if (pending.client.panels()?.panel(pending.path) != null) {
            cancelRemoval()
            if (pending.stage != Stage.CHECKING) pending.client.fetchDashboard(pending.path)
        }
    }

    private enum class Stage { GRACE, CHECKING, WAITING_FOR_IDLE }

    /** Only an already drawn dashboard gets a grace period. A second negative answer may still need to wait for idle. */
    private inner class Removal(
        val root: String, val path: String, val client: HaDashboardClient, val connection: Int,
        val current: () -> Boolean, val leave: (String?) -> Unit,
    ) : Runnable {
        var stage = Stage.GRACE

        fun active() = current() && client.connection == connection

        fun confirmed() {
            main.removeCallbacks(this)
            stage = Stage.WAITING_FOR_IDLE
            run()
        }

        override fun run() {
            if (removal !== this) return
            if (!active()) return cancelRemoval()
            if (stage == Stage.GRACE) {
                stage = Stage.CHECKING
                return client.fetchDashboard(path)
            }
            var free = false
            page.whenUnused { free = true }
            if (!free || !client.accessKnown()) {
                main.postDelayed(this, RECHECK_MS)
                return
            }
            cancelRemoval()
            val panels = client.panels()
            if (panels == null || panels.panel(path) != null) return client.fetchDashboard(path)
            val target = at(root)?.let(::addressPath)
            val panel = target?.let { panels.panel(it) }
            val browser = panel == null || target == HaDashboardClient.DEFAULT_DASHBOARD_PANEL && panel.isNull("config")
            sent = browser
            leave(if (browser) root else null)
            if (!browser) page.open(root)
        }
    }

    /**
     * Home Assistant's own page went to [url] from the root it was sent to ([frontend]): true while that's still the root,
     * which its router replaces at once, and when it led to a dashboard that isn't the one Vitro knew, which Vitro opens.
     * Any other panel, such as Calendar, is where the root leads now too, and stays that page's.
     */
    fun routed(url: String?): Boolean {
        if (recovering && url != null) {
            if (isRoot(url)) return true
            val panel = addressPath(url).substringBefore('/')
            if (!onPanelsHa(url) || panel != "home" && panel != "auth") recovering = false
        }
        if (!sent || url == null || FallbackReturn.inFrontendWorkflow(url)) return false
        if (isRoot(url)) return true
        val origin = OAuth.origin(url) ?: return false
        val path = addressPath(url)
        val panel = path.substringBefore('/')
        if (panel == "auth") return false
        sent = false
        if (page.start?.let(::isRoot) != true) return false
        val last = path(origin)
        // No panel has a dot: that's a page such as onboarding.html.
        if (!onPanelsHa(url) || '.' in panel || path == last || path.startsWith("$last/")) return false
        known = origin to panel
        if (!LovelaceParser.isDashboardUrl(url)) return false
        main.post { page.start?.takeIf(::isRoot)?.let(page::open) }
        return true
    }

    /**
     * Home Assistant said which panel the root opens ([DefaultPanel.Answer]): [settled] once it has started, [gone] when
     * it's only in place of a default the user doesn't have. [warm]: its client's; [dashboard]: the one the page opens.
     */
    fun answered(origin: String, path: String, settled: Boolean, gone: Boolean, warm: WarmStart, dashboard: () -> String?) {
        if (!DefaultPanel.validPath(path)) return
        val last = path(origin)
        if (last != null && !settled) return
        // Home Assistant's page may still be asked for the answer before this one, which counts no more.
        val from = leaving ?: last
        stay()
        this.warm = warm
        val corrects = first
        if (settled) first = false
        instead = null
        if (path == last) {
            // Nothing moves. It may have been said only for the time Home Assistant took to start: now it's to keep.
            return warm.rootPanel(path)
        }
        // Where the page is, if the root led it there. Nowhere to go when it's back to that one.
        val start = page.start?.takeIf { from != null && from != path && isRoot(it) && page.shows(address(it, from)) }
        if (gone && last != null && (start == null || page.drawn)) {
            instead = origin to path
            return
        }
        known = origin to path
        if (settled) warm.rootPanel(path)
        waiting?.takeIf { OAuth.origin(it) == origin }?.let {
            page.open(it)
            return warm.onAccessKnown(dashboard()) // Home's kept layout, which nobody could ask for before
        }
        if (start == null) return
        if (!page.drawn) return page.open(start)
        untouchedSince = SystemClock.elapsedRealtime() - if (corrects) 0 else ALONE_MS
        if (!touches.untouchedSince(untouchedSince)) return
        leaving = from
        main.postDelayed(tooLate, ANSWER_MS)
        page.whenUnused(::idle)
    }

    /** Nothing of anybody's is open in the page, as asked. Somebody may have come to it since. */
    fun idle() {
        val from = leaving ?: return
        stay()
        if (!touches.untouchedSince(untouchedSince)) return
        page.start?.takeIf { isRoot(it) && page.shows(address(it, from)) }?.let(page::open)
    }

    private fun stay() {
        leaving = null
        main.removeCallbacks(tooLate)
    }

    /** [url], the page's address, or the root if that's what led there: another user's leads elsewhere. */
    fun asked(url: String?): String? {
        val start = page.start?.takeIf(::isRoot) ?: return url
        return if (url != null && at(start)?.let(page::shows) == true) start else url
    }

    /** Another Home Assistant or sign-in, or the page ends. */
    fun forget() {
        cancelRemoval()
        admin = false
        recovering = false
        stay()
        known = null
        instead = null
        warm = null
        first = true
    }

    companion object {
        /** An integration may briefly take down both the panel and its config while it reloads. */
        private const val GRACE_MS = 10_000L

        /** Check again while a gesture or dialog holds the removed dashboard. */
        private const val RECHECK_MS = 250L

        /** How long nobody may have touched the page before it follows a changed default. */
        const val ALONE_MS = 30_000L

        /** How long Home Assistant's own page has to say that nothing is open in it: longer, and something is. */
        const val ANSWER_MS = 2_000L

        /** What the answer for [origin] is kept under: two homes at one address each have their own ([HaPageData.space]). */
        fun name(origin: String): String = "$origin\u0000${HaPageData.space}"

        /** As `navigate` in HA's `hass-router-page.ts`: the root's query stays, its fragment goes. */
        private fun address(root: String, path: String): String =
            "${OAuth.origin(root)}/$path" + root.substringBefore('#').substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" }
    }
}

/** The page's frame, the native view and Home Assistant's page both in it: when somebody last touched either. */
internal class TouchedFrame(context: Context) : FrameLayout(context) {
    private var touched = Long.MIN_VALUE
    private val elsewhere = TapElsewhere { this }
    internal val fieldAbove = FieldAboveKeyboard(this)
    var onDetach: () -> Unit = {}

    override fun onDetachedFromWindow() {
        onDetach()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touched = SystemClock.elapsedRealtime()
        elsewhere.before(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        touched = SystemClock.elapsedRealtime()
        return super.dispatchKeyEvent(event)
    }

    /** Whether nobody touched it after [time] (as [SystemClock.elapsedRealtime]). */
    fun untouchedSince(time: Long): Boolean = touched <= time
}

/** Nobody is at the dashboard, nor has its sidebar or menu open. */
internal fun VitroView.unused(): Boolean = !sidebar.open && !header.menu.open && !inUse()

/**
 * Whether the page at [location] is where [address] starts: that view, or its dashboard's first by number. For a dashboard
 * whose views Vitro doesn't know: a hidden view may come before the one that opens ([landsOn] knows).
 */
internal fun startsAt(address: String, location: String?): Boolean =
    location != null && OAuth.origin(location) == OAuth.origin(address) && !addressPath(location).startsWith("auth/") &&
        !FrontendUrls.shouldReturnOnIdle(location, address)

/** The address of the view this dashboard, at [address], opens on for [userId]: a hidden one may come before it. */
internal fun DashboardConfig.startUrl(address: String, userId: String?): String? =
    views.getOrNull(viewIndex(null, userId))?.let { buildViewUrl(OAuth.origin(address), LovelaceParser.parseRoute(address).first, it.path ?: it.index.toString()) }
