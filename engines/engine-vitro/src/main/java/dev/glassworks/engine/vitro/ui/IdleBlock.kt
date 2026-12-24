/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.ViewFooter
import dev.glassworks.engine.vitro.model.ViewHeader
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject

/** An engine's page whose dashboard views can also be drawn beside it ([IdleBlock]). */
internal interface BlockPage : Page {
    val vitroView: VitroView

    /** [IdleBlock]'s `mayOpen`. */
    fun mayOpenBlock(dashboard: String?): Boolean?

    override fun openBlock(block: ViewBlock, done: (View?, ViewProblem?) -> Unit): AutoCloseable? =
        IdleBlock(vitroView, block, ::mayOpenBlock, done).also { it.open() }
}

/**
 * A dashboard view as one see-through block over the screensaver (#3923), or in a notification, where people use it
 * ([ViewBlock.use]), on the page's own connection.
 *
 * The view's cards are built by a second, bare [VitroView] that shares [page]'s [VitroSession] (states, sign-in, the
 * socket), so there's no second connection and [page] keeps its dashboard. The block has a set width and is as tall as
 * its cards. No badges, sidebar, header, footer, pop-ups or pinned cards. Native cards only: a web card is a surface of
 * its own, which can't be see-through over a picture.
 *
 * It can be up for hours with nobody there to notice, so it never shows what may no longer be so: it goes when Home Assistant
 * stays away for [AWAY_MS], and it's read again when Home Assistant is back, changes a dashboard, or changes who may open
 * one. [done] hears of each change. Main thread.
 */
internal class IdleBlock(
    private val page: VitroView,
    private val block: ViewBlock,
    /**
     * Whether Home Assistant's own page opens a dashboard for the page's user: its config comes to anyone who asks. Null
     * while Home Assistant hasn't said who that is and what they may open.
     */
    private val mayOpen: (dashboard: String?) -> Boolean?,
    private val done: (View?, ViewProblem?) -> Unit,
) : AutoCloseable {
    /** What's on screen: the view it was made from, the bare [VitroView] that holds its cards, and all it made. */
    private class Shown(val from: String, val host: VitroView, val cards: List<View>)

    private var shown: Shown? = null

    /** The reason last given, while nothing shows. */
    private var said: ViewProblem? = null
    private var unfollow: (() -> Unit)? = null

    /** The entities of a new version that waits for its states: they take [unfollow]'s place once it's built. */
    private var coming: (() -> Unit)? = null
    private val endings = ArrayList<() -> Unit>()
    private var closed = false

    /** Counts the times it was read: an answer, or a wait for states, from before the last one is dropped. */
    private var reading = 0
    private val readAgain = Runnable { read() }
    private val away = Runnable { gone(ViewProblem.OFFLINE) }

    /** Whether a sheet was open over the page when [ViewBlock.use] last heard. */
    private var sheet = false

    /** The connection is down, and [away] counts from the moment it went: each failed try to come back says so again. */
    private var down = false

    fun open() {
        if (block.use != null) {
            // Every sheet is a layer of the page. It leaves before the page knows it closed, so this looks a turn later.
            sheet = page.sheetOpen
            page.setOnHierarchyChangeListener(sheets)
            endings += { page.setOnHierarchyChangeListener(null) }
        }
        page.session?.let { session ->
            endings += session.watchConnection { up -> page.mainHandler.post { if (!closed) connection(up) } }
            listen(session, "lovelace_updated") { data -> named(data.opt("url_path") as? String) == named(block.dashboard) }
            listen(session, "panels_updated") { true }
        }
        read()
    }

    private val sheets = object : ViewGroup.OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View?, child: View?) = look()
        override fun onChildViewRemoved(parent: View?, child: View?) = look()
        private fun look() {
            page.mainHandler.post {
                val now = page.sheetOpen
                if (closed || now == sheet) return@post
                sheet = now
                block.use?.onSheet?.invoke(now)
            }
        }
    }

    /** Reads the view again each time Home Assistant tells of an [event] that [concerns] it. */
    private fun listen(session: VitroSession, event: String, concerns: (data: JSONObject) -> Boolean) {
        val ask = JSONObject().put("type", "subscribe_events").put("event_type", event)
        endings += session.subscribeWs(ask, { e -> if (concerns(e.optJSONObject("data") ?: JSONObject())) page.mainHandler.post(::soon) }, {})
    }

    private fun connection(up: Boolean) {
        if (up) {
            down = false
            page.mainHandler.removeCallbacks(away)
            soon() // what changed while it was down was never heard of
        } else if (!down) {
            down = true
            // Also while nothing shows yet: a view that waits for its states is built with the ones it has.
            page.mainHandler.postDelayed(away, AWAY_MS)
        }
    }

    /** One read for a burst of changes, after the page has heard of them too: it knows who may open what. */
    private fun soon() {
        if (closed) return
        page.mainHandler.removeCallbacks(readAgain)
        page.mainHandler.postDelayed(readAgain, SOON_MS)
    }

    private fun read() {
        if (closed) return
        val session = page.session ?: return gone(ViewProblem.OFFLINE)
        when (mayOpen(block.dashboard)) {
            null -> return if (shown == null) gone(ViewProblem.OFFLINE) else soon()
            false -> return gone(ViewProblem.MISSING)
            true -> Unit
        }
        val mine = ++reading
        val ask = JSONObject().put("type", "lovelace/config").put("force", false)
        if (block.dashboard != null) ask.put("url_path", block.dashboard)
        // Answered and parsed on the socket's thread.
        session.callWs(ask) { ok, result, error ->
            val config = (result as? JSONObject)?.takeIf { ok }?.let { runCatching { LovelaceParser.parseDashboard(it) }.getOrNull() }
            val refused = error?.opt("code")
            page.mainHandler.post {
                if (closed || mine != reading) return@post
                when {
                    config != null -> show(config)
                    // The default dashboard with no config is the one Home Assistant makes up.
                    refused == "config_not_found" -> gone(if (block.dashboard == null) ViewProblem.GENERATED else ViewProblem.MISSING)
                    ok || refused == "unauthorized" -> gone(ViewProblem.MISSING)
                    // Home Assistant still starting, or gone, which [connection] tells.
                    else -> if (shown == null) gone(ViewProblem.OFFLINE) else {
                        dropComing()
                        page.mainHandler.postDelayed(readAgain, AGAIN_MS)
                    }
                }
            }
        }
    }

    private fun show(config: DashboardConfig) {
        if (config.strategy) return gone(ViewProblem.GENERATED)
        val index = config.viewIndex(block.view, page.currentUserId())
        // An unknown path opens the first view on a dashboard; here that would be the wrong one, all night. Without one it's
        // the first the user sees; a view hidden from them opens by its address, as in Home Assistant.
        val view = config.views.getOrNull(index)?.takeIf {
            if (block.view == null) it.visibleTo(page.currentUserId()) else it.path == block.view || block.view == index.toString()
        }?.let(::drawn) ?: return gone(ViewProblem.MISSING)
        problem(view)?.let { return gone(it) }
        // As it is already: a newer version that was still waiting was taken back.
        if (shown?.from == view.raw.toString()) dropComing() else follow(view)
    }

    /** [view] with only what the block draws of it, so that what's checked and followed is what's built. */
    private fun drawn(view: ViewConfig): ViewConfig = view.copy(
        cards = if (view.type == "panel") view.cards.take(1) else view.cards,
        badges = emptyList(), sidebar = null, header = ViewHeader.NONE, footer = ViewFooter.NONE,
    )

    private fun problem(view: ViewConfig): ViewProblem? = when {
        view.strategy -> ViewProblem.GENERATED
        CardRouter.followsAllEntities(view) -> ViewProblem.PICKS_ENTITIES
        (CardRouter.tierCounts(view, IslandScripts.of(page.resourcesList))[CardTier.WEB_ISLAND] ?: 0) > 0 -> ViewProblem.NEEDS_WEB
        page.fallbackReason(view) != null -> ViewProblem.NEEDS_WEB
        else -> null
    }

    /** Follows the view's entities beside the page's, and builds once they're here (or after [STATES_WAIT_MS]). */
    private fun follow(view: ViewConfig) {
        val session = page.session ?: return gone(ViewProblem.OFFLINE)
        val mine = reading
        val ids = CardRouter.referencedEntities(view)
        val follows = session.followWhile(ids)
        dropComing()
        coming = follows
        session.loadDisplay(ids)
        var waited = 0L
        fun check() {
            if (closed || mine != reading) return
            if (waited < STATES_WAIT_MS && ids.any { page.store[it] == null && !page.store.isMissing(it) }) {
                waited += STATES_CHECK_MS
                page.mainHandler.postDelayed(::check, STATES_CHECK_MS)
                return
            }
            val last = shown
            val made = build(view) ?: return gone(ViewProblem.NEEDS_WEB)
            unfollow?.invoke()
            unfollow = coming
            coming = null
            said = null
            done(made, null)
            last?.let(::release)
        }
        check()
    }

    private fun dropComing() {
        coming?.invoke()
        coming = null
    }

    private fun build(view: ViewConfig): View? {
        val session = page.session ?: return null
        val h = VitroView(page.context, page.store, Color.TRANSPARENT)
        h.removeAllViews() // the header, sidebar and toasts: only the cards go in
        h.session = session
        // Setting it said that sheets open over the block: they open over the page.
        session.stateDraws.sheetOpen = { page.sheetOpen }
        h.currentUserId = page.currentUserId
        if (page.resourcesKnown) h.resourcesList = page.resourcesList
        h.setThemes(page.themeCatalog)
        // Over a photo light text, whatever the photo; to use, as the dashboard beside it.
        h.setUserTheme(ProfileTheme(page.userThemeName, dark = block.use == null || page.darkMode))
        val made = ArrayList<View>()
        val now = Shown(view.raw.toString(), h, made)
        h.scheduler.made = made
        val pinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
        h.scheduler.pendingPinned = pinned // card-mod's `position: fixed` cards go here, not into the layout
        // A card that throws is HA's error card in its place ([buildCard]): this guards the layout round them.
        val built = h.runGuarded("build") {
            val resolved = ThemeResolver.resolve(h.themeCatalog, h.darkMode, view.theme ?: h.userThemeName)
            val theme = if (block.clearCards) resolved.withoutCardSurface() else resolved
            val ctx = h.cardContext(theme, viewIndex = -1, viewType = view.type)!!
                .let { VitroCardContext(it.session, it.scope.copy(lookOnly = block.use == null)) }.withFontFamily(VitroFonts.familyFor(theme))
            val cards = h.layOut(view, ctx)
            cards.layoutDirection = page.layoutDirection
            h.addView(cards, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        h.scheduler.made = null
        h.scheduler.pendingPinned = null
        if (!built) {
            release(now)
            return null
        }
        pinned.forEach { (card, _) -> releaseBuildListeners(card) }
        shown = now
        if (block.use != null) return h // as tall as its cards: whoever placed it scrolls what doesn't fit
        return IdleBlockFrame(h, h.px(INSET_DP.toFloat()), shaded = block.clearCards, about = view.title.ifEmpty { null })
    }

    /** [VitroView.buildViewTree]'s layouts, for a block [ViewBlock.widthDp] wide that doesn't scroll. */
    private fun VitroView.layOut(view: ViewConfig, ctx: VitroCardContext): View {
        fun card(card: CardConfig, on: VitroCardContext = ctx) = wrapVisibility(card, buildCard(card, on, fillViewport = false), ctx)
        val only = view.cards.firstOrNull()
        return when {
            view.type == "panel" && only != null -> FrameLayout(context).apply {
                addView(card(only, ctx.forPanel(only.type)), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            view.isSectionsLayout -> buildSectionsLayout(view, ctx, block.widthDp)
            view.type == "sidebar" -> buildSidebarLayout(view.cards, ctx, block.widthDp)
            view.layoutCardType != null -> LayoutCardView(ctx, layoutViewCard(view), { child ->
                if (pinIfFixed(child, ctx)) wrapVisibility(child, LayoutCardView.PinnedSlot(context), ctx) else card(child)
            }, block.widthDp)
            else -> buildMasonryLayout(view.cards, ctx, block.widthDp)
        }
    }

    /** Nothing shows any more, for [problem]. Said once for each. */
    private fun gone(problem: ViewProblem) {
        page.mainHandler.removeCallbacks(away)
        page.mainHandler.removeCallbacks(readAgain)
        reading++
        val last = shown
        shown = null
        dropComing()
        unfollow?.invoke()
        unfollow = null
        if (last == null && said == problem) return
        said = problem
        // Never from inside [open]: its caller has nothing to close yet.
        page.mainHandler.post { if (!closed && said == problem) done(null, problem) }
        last?.let { page.mainHandler.post { release(it) } }
    }

    private fun release(it: Shown) {
        it.cards.forEach(::releaseBuildListeners)
        releaseBuildListeners(it.host)
        it.host.cancelPendingBuilds()
        WebFonts.removeListener(it.host.fontListener)
        it.host.session = null
    }

    /** Ends its cards and stops following its entities. */
    override fun close() {
        if (closed) return
        closed = true
        page.mainHandler.removeCallbacks(away)
        page.mainHandler.removeCallbacks(readAgain)
        endings.forEach { it() }
        dropComing()
        unfollow?.invoke()
        shown?.let(::release)
        shown = null
    }

    companion object {
        /** The room round the cards, inside the block. */
        const val INSET_DP = 24
        const val STATES_WAIT_MS = 1_500L
        private const val STATES_CHECK_MS = 50L

        /** How long Home Assistant may be away before what shows is too old to trust: a restart of the Wi-Fi is no reason to blink. */
        const val AWAY_MS = 15_000L
        private const val SOON_MS = 500L

        /** How soon it asks again when Home Assistant couldn't say what a view that's up looks like now. */
        private const val AGAIN_MS = 5_000L

        /** The default dashboard's name in Home Assistant's events: `lovelace` or none. */
        private fun named(path: String?): String = path?.takeIf { it.isNotEmpty() } ?: "lovelace"
    }
}

/** This theme with nothing drawn behind a card's content, and its text light enough for a photo. Icons keep their colors. */
internal fun ResolvedTheme.withoutCardSurface(): ResolvedTheme = copy(
    vars = vars + mapOf(
        "ha-card-background" to "transparent",
        "ha-card-border-width" to "0",
        "ha-card-border-color" to "transparent",
        "ha-card-box-shadow" to "none",
        "ha-card-backdrop-filter" to "none",
        "primary-text-color" to "#ffffff",
        "secondary-text-color" to "#ececec",
    ),
    cardBackgroundColor = Color.TRANSPARENT,
    cardBorderColor = Color.TRANSPARENT,
    cardBorderWidthDp = 0f,
    cardElevationDp = 0f,
    primaryTextColor = Color.WHITE,
    secondaryTextColor = 0xFFECECEC.toInt(),
)
