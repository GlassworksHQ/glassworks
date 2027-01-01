/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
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
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * A dashboard view as one see-through block over the screensaver (#3923), or in a notification, where people use it
 * ([ViewBlock.use]), on the page's own connection.
 *
 * The view's cards are built by a second, bare [VitroView] that shares [page]'s [VitroSession] (states, sign-in, the
 * socket), so there's no second connection and [page] keeps its dashboard. The block has a set width and is as tall as
 * its cards. No badges, sidebar, header, footer, pop-ups or pinned cards. Native cards only: a web card is a surface of
 * its own, which can't be see-through over a picture.
 *
 * It can be up for hours with nobody there to notice, so it never shows what may no longer be so: it's read again when Home
 * Assistant is back, changes a dashboard, or changes who may open one, and it goes when that isn't answered in [AWAY_MS].
 * [done] hears of each change. Main thread.
 */
internal class IdleBlock(
    private val page: VitroView,
    private val block: ViewBlock,
    /**
     * Whether Home Assistant's own page opens a dashboard for the page's user: its config comes to anyone who asks. Null
     * while Home Assistant hasn't said who that is and what they may open.
     */
    private val mayOpen: (dashboard: String?) -> Boolean?,
    /** [BlockOpens]' question. */
    private val inFrontend: (CardScope.Opens) -> Boolean,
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

    /** For a view people use: what its cards open on the page. */
    private val opens = block.use?.let { BlockOpens(page, it, inFrontend) }

    /** For a view over the screensaver: what a tap on it may do. */
    private val taps = block.taps?.let { SaverTaps(page.mainHandler, it) }

    /** The page's theme or language changed: what shows is built again, though the view is the same. */
    private var stale = false

    private var down = false

    /** [away] counts, from the moment what shows was no longer sure: each failed try to be sure again leaves it as it is. */
    private var doubted = false

    fun open() {
        if (opens != null) {
            endings += opens::close
            page.onRestyled = { stale = true; soon() }
            endings += { page.onRestyled = null }
        }
        page.session?.let { session ->
            endings += session.watchConnection { up -> page.mainHandler.post { if (!closed) connection(up) } }
            listen(session, "lovelace_updated") { data -> named(data.opt("url_path") as? String) == named(block.dashboard) }
            listen(session, "panels_updated") { true }
        }
        read()
    }

    /** Reads the view again each time Home Assistant tells of an [event] that [concerns] it. */
    private fun listen(session: VitroSession, event: String, concerns: (data: JSONObject) -> Boolean) {
        val ask = JSONObject().put("type", "subscribe_events").put("event_type", event)
        endings += session.subscribeWs(ask, { e -> if (concerns(e.optJSONObject("data") ?: JSONObject())) page.mainHandler.post(::soon) }, {})
    }

    private fun connection(up: Boolean) {
        down = !up
        // Up, what changed meanwhile was never heard of. Down also counts while nothing shows yet: a view that waits for its
        // states is built with the ones it has.
        if (up) soon() else doubt()
    }

    private fun doubt() {
        if (doubted) return
        doubted = true
        page.mainHandler.postDelayed(away, AWAY_MS)
    }

    /** Home Assistant just gave the view to a user who may open it. */
    private fun sure() {
        if (down) return
        doubted = false
        page.mainHandler.removeCallbacks(away)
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
            null -> return if (shown == null) gone(ViewProblem.OFFLINE) else {
                doubt()
                soon()
            }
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
                    config != null -> {
                        sure()
                        show(config)
                    }
                    // The default dashboard with no config is the one Home Assistant makes up.
                    refused == "config_not_found" -> gone(if (block.dashboard == null) ViewProblem.GENERATED else ViewProblem.MISSING)
                    ok || refused == "unauthorized" -> gone(ViewProblem.MISSING)
                    // Home Assistant still starting, or gone, which [connection] tells.
                    else -> if (shown == null) gone(ViewProblem.OFFLINE) else {
                        dropComing()
                        doubt()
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
        if (shown?.from == view.raw.toString() && !stale) dropComing() else follow(view)
    }

    /** [view] with only what the block draws of it, so that what's checked and followed is what's built. */
    private fun drawn(view: ViewConfig): ViewConfig = view.copy(
        cards = if (view.type == "panel") view.cards.take(1) else view.cards,
        badges = emptyList(), sidebar = null, header = ViewHeader.NONE, footer = ViewFooter.NONE,
    )

    private fun problem(view: ViewConfig): ViewProblem? {
        val scripts = IslandScripts.of(page.resourcesList)
        return when {
            view.strategy -> ViewProblem.GENERATED
            CardRouter.followsAllEntities(view) -> ViewProblem.PICKS_ENTITIES
            (CardRouter.tierCounts(view, scripts)[CardTier.WEB_ISLAND] ?: 0) > 0 -> ViewProblem.NEEDS_WEB
            page.iconSetRoute(view, scripts).islands.isNotEmpty() -> ViewProblem.NEEDS_WEB
            needsFrontend(view) -> ViewProblem.NEEDS_WEB
            else -> null
        }
    }

    /** The page keeps its answer by the config it asked about, and this one is new with each read: it would pile up (#4154). */
    private fun needsFrontend(view: ViewConfig): Boolean = try {
        page.fallbackReason(view) != null
    } finally {
        page.islands.forgetVerdict(view)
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
            if (waited < STATES_WAIT_MS && !ids.all(page.store::isSettled)) {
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
        stale = false
        val own = BesideContext(page.context)
        val h = VitroView(own, page.store, Color.TRANSPARENT)
        own.view = WeakReference(h)
        h.removeAllViews() // the header, sidebar and toasts: only the cards go in
        h.viewport = page.viewport // its cards stand over the page: its conditions are the page's, not this block's size
        page.viewport.roots += h
        h.session = session
        // The page's own check sends the page's views to Home Assistant. This block leaves by what it is told then.
        session.energyChecks[h] = { if (!closed && needsFrontend(view)) soon() }
        session.viewReads[h] = { if (!closed) soon() }
        // Setting it said that sheets open over the block, and that its builds share their frames with the graphs: the page's do.
        session.stateDraws.sheetOpen = { page.sheetOpen }
        session.graphTurns.frames = page.scheduler
        h.currentUserId = page.currentUserId
        if (page.resourcesKnown) h.resourcesList = page.resourcesList
        h.setThemes(page.themeCatalog)
        h.setUserTheme((page.themeCatalog.profile ?: ProfileTheme()).copy(name = page.userThemeName, dark = block.ink.dark))
        val made = ArrayList<View>()
        val now = Shown(view.raw.toString(), h, made)
        h.scheduler.made = made
        val pinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
        h.scheduler.pendingPinned = pinned // card-mod's `position: fixed` cards go here, not into the layout
        // A card that throws is HA's error card in its place ([buildCard]): this guards the layout round them.
        val built = h.runGuarded("build") {
            val resolved = h.viewTheme(view)
            val theme = if (block.clearCards) resolved.withoutCardSurface(block.ink) else resolved
            val ctx = h.cardContext(theme, viewIndex = -1, viewType = view.type)!!
                .let { VitroCardContext(it.session, it.scope.copy(beside = CardScope.Beside(block.ink.takeIf { block.clearCards }, opens?.let { o -> o::opens }, taps))) }.withFontFamily(VitroFonts.familyFor(theme))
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
        if (block.use != null) {
            OpenWindows.use(h, page)
            return h // as tall as its cards: whoever placed it scrolls what doesn't fit
        }
        taps?.let { OpenWindows.tapped(h, it) }
        return IdleBlockFrame(h, (INSET_DP * h.resources.screenDensity).toInt(), shaded = block.clearCards, about = view.title.ifEmpty { null }, taps)
    }

    /** [VitroView.buildViewTree]'s layouts, for a block [ViewBlock.widthPx] wide that doesn't scroll. */
    private fun VitroView.layOut(config: ViewConfig, ctx: VitroCardContext): View {
        val view = ViewMedia(viewport).of(config)
        fun card(card: CardConfig, on: VitroCardContext = ctx) = wrapVisibility(card, buildCard(card, on, fillViewport = false), ctx)
        val only = view.cards.firstOrNull()
        val wide = (block.widthPx / dp).toInt()
        return when {
            view.type == "panel" -> FrameLayout(context).apply {
                if (only != null && !pinIfFixed(only, ctx)) addView(card(only, ctx.forPanel(only.type)), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            view.isSectionsLayout -> buildSectionsLayout(view, ctx, wide)
            view.type == "sidebar" -> buildSidebarLayout(view.cards, ctx, wide)
            view.layoutCardType != null -> LayoutCardView(ctx, layoutViewCard(view), { child ->
                if (pinIfFixed(child, ctx)) wrapVisibility(child, LayoutCardView.PinnedSlot(context), ctx) else card(child)
            }, wide)
            else -> buildMasonryLayout(view.cards, ctx, wide)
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
        taps?.waits()
        ActionGestures.clear(it.host) // a tap that waits for a second one goes with its card
        OpenWindows.letGo(it.host)
        it.cards.forEach(::releaseBuildListeners)
        releaseBuildListeners(it.host)
        page.viewport.roots -= it.host
        it.host.cancelPendingBuilds()
        WebFonts.removeListener(it.host.fontListener)
        it.host.session?.viewReads?.remove(it.host)
        it.host.session = null
    }

    /** Ends its cards and stops following its entities. */
    override fun close() {
        if (closed) return
        closed = true
        taps?.close()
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

/** This theme with nothing to see behind a card's content ([ViewBlock.Ink.ground]), and its text in [ink]. Icons keep their colors. */
internal fun ResolvedTheme.withoutCardSurface(ink: ViewBlock.Ink = ViewBlock.Ink.OVER_A_PHOTO): ResolvedTheme {
    val overlay = mapOf(
        "ha-card-background" to (ink.ground?.let(::css) ?: "transparent"),
        "ha-card-border-width" to "0",
        "ha-card-border-color" to "transparent",
        "ha-card-box-shadow" to "none",
        "ha-card-backdrop-filter" to "none",
        "primary-text-color" to css(ink.text),
        "secondary-text-color" to css(ink.quiet),
    ) + ink.ground?.let { mapOf("card-background-color" to css(it)) }.orEmpty()
    return copy(
        vars = vars + overlay,
        themeDeclared = themeDeclared + overlay,
        cardBackgroundColor = ink.ground ?: Color.TRANSPARENT,
        cardBackgroundLayers = null,
        cardBorderColor = Color.TRANSPARENT,
        cardBorderWidthDp = 0f,
        cardElevationDp = 0f,
        primaryTextColor = ink.text,
        secondaryTextColor = ink.quiet,
        solidCardColor = ink.ground ?: Color.TRANSPARENT,
    )
}

private fun css(color: Int) = "#%06x".format(java.util.Locale.ROOT, color and 0xFFFFFF)
