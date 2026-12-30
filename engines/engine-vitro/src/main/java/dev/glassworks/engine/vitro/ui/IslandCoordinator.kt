/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.Log
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.logCardType
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG

/**
 * What a [VitroView] keeps about its island cards across builds, and what it learns from them: the islands a rebuild
 * gave up for the next build to take back ([islandPool]), how many island pages one view may open on this device
 * ([islandBudget]) and each view's count of them ([scriptVerdict]), the cards whose page kept dying and the views
 * given up with them ([countIslandLoss], [gaveUpIslands], [gaveUpViews]), and the islands' reports: a card that needs
 * HA's frontend ([cardNeedsFrontend], [cardFailedInIsland]), a row auto-entities matched that only HA draws
 * ([matchedNeedFrontend]), a card's `getCardSize()` ([islandCardSize]), each under the Home Assistant it's about
 * ([serverGeneration]). [VitroView] owns one, for as long as it lives. Walking a built tree's islands (showing,
 * retiring, a page gone) stays VitroView's (VitroIslandHost.kt).
 *
 * Threading: main thread, except [gaveUpIslands] and [gaveUpViews] (concurrent maps Settings → Labs reads from any
 * thread, through [VitroView.gaveUpReason]) and [serverGeneration] (volatile, read as the engine builds a card's
 * context). The main-thread members check it ([VitroThreads], in tests).
 */
internal class IslandCoordinator(private val view: VitroView, islandBudget: Int) {
    /**
     * Island cards' page losses ([islandPagesGone]), by card (its config's text): when each happened, the last
     * [MAX_ISLAND_LOSSES] kept. Main thread.
     */
    private val islandLosses = HashMap<String, ArrayDeque<Long>>()

    /**
     * Island cards given up for (their config's text) and why: each page died [MAX_ISLAND_LOSSES] times within
     * [ISLAND_LOSS_WINDOW_MS] (a card that crashes its content process, or a view whose islands the system keeps
     * killing). Their views go to HA's frontend, one page for all of it, until Reload tries the card again, once
     * ([retryGiveUps]), or another Home Assistant ([forgetServer]). A card edited since is another card, and gets its
     * own chances. All of it lives as long as the page ([VitroView]): a new page starts with none.
     */
    val gaveUpIslands = java.util.concurrent.ConcurrentHashMap<String, WebFallback.Decision>()

    /**
     * The cards ([gaveUpIslands]' keys) a Reload has tried again: one given up again stays given up on the next
     * ([retryGiveUps]). Main thread.
     */
    private val retriedIslands = HashSet<String>()

    /**
     * Page losses of the [retriedIslands] since their retry, by card: not windowed, and kept through Reloads, so
     * [MAX_ISLAND_LOSSES] of them give a card up for good however far apart they come (#1862 review). Main thread.
     */
    private val retriedLosses = HashMap<String, Int>()

    /** The given-up cards each [gaveUpViews] entry went for, by its key: Reload gives a view back with its cards'. */
    private val gaveUpViewCards = HashMap<String, MutableSet<String>>()

    /**
     * The views a given-up island card was in ([viewKey]) and why: they go to HA's frontend whatever the card's config
     * held when it ran (an auto-entities child carries the entity it matched, which the view's own config doesn't).
     */
    private val gaveUpViews = java.util.concurrent.ConcurrentHashMap<String, WebFallback.Decision>()

    /**
     * What [view]'s config says with the dashboard's island scripts: its island pages, its Bubble reason, and the Bubble
     * cards its theme has a say in.
     */
    class ScriptVerdict(val scripts: IslandScripts, val islands: Int, val bubble: String?, val bubbles: ThemedBubbles)

    /**
     * [ScriptVerdict]s by view config (its identity; a new dashboard's configs are new objects, and
     * [VitroView.setDashboard] lets the old ones go). Both answers follow from the config and the scripts alone, so a
     * view's are worked out once per script list, not on every open ([fallbackReason] runs on each). Main thread.
     */
    private val scriptVerdicts = java.util.IdentityHashMap<ViewConfig, ScriptVerdict>()

    /**
     * The most island pages one view opens on this device ([IslandBudget]): a view with more goes to HA's frontend.
     * Tests set it.
     */
    var islandBudget: Int = islandBudget

    /** Islands a rebuild gave up ([WebIslandCardView.handOff]), by card key, until the build takes them back. */
    private val islandPool = HashMap<String, ArrayDeque<WebIslandCardView.Island>>()

    /**
     * Which Home Assistant the islands' reports are about: [forgetServer] moves it on, and a report made under an
     * older one ([islandCardSize]) is dropped (Sourcery on #952). The engine reads it as it builds each card's context.
     */
    @Volatile var serverGeneration: Int = 0
        private set

    /** A view of this dashboard, as [gaveUpViews] keys it: its place and its config. */
    fun viewKey(view: ViewConfig): String = "${view.index}:${view.raw}"

    /** Why [view] went to HA's frontend after its islands kept failing ([gaveUpViews]), or null. Any thread. */
    fun gaveUpReason(view: ViewConfig): String? = gaveUpDecision(view)?.reason
    fun gaveUpDecision(view: ViewConfig) = if (gaveUpViews.isEmpty()) null else gaveUpViews[viewKey(view)]

    /** [view]'s [ScriptVerdict] with [resources]' scripts, worked out once per script list. Main thread. */
    fun scriptVerdict(view: ViewConfig, resources: List<LovelaceResource>): ScriptVerdict {
        VitroThreads.assertMain("IslandCoordinator.scriptVerdict")
        val scripts = IslandScripts.of(resources)
        scriptVerdicts[view]?.let { if (it.scripts == scripts) return it }
        return ScriptVerdict(scripts, IslandBudget.islandCount(view, scripts), BubbleFallback.reason(view, scripts), ThemedBubbles.of(view, scripts))
            .also { scriptVerdicts[view] = it }
    }

    /** [view] isn't one of the dashboard's, so its [ScriptVerdict] would never be asked for again. Main thread. */
    fun forgetVerdict(view: ViewConfig) {
        VitroThreads.assertMain("IslandCoordinator.forgetVerdict")
        scriptVerdicts.remove(view)
    }

    /** A new dashboard, or another Home Assistant: its view configs' [ScriptVerdict]s go. */
    fun forgetVerdicts() {
        VitroThreads.assertMain("IslandCoordinator.forgetVerdicts")
        scriptVerdicts.clear()
    }

    /**
     * What this session learned about [card] with [resources]: its island page kept dying ([countIslandLoss]), or,
     * for a card that goes to an island, it needs HA's frontend ([IslandFrontend]).
     */
    fun learnedReason(card: CardConfig, resources: List<LovelaceResource>): String? {
        // An SVG picture of its own that Vitro doesn't draw as HA does (#1804), native card or island alike.
        SvgFallback.cardReason(card, view.haOrigin())?.let { return it }
        if (gaveUpIslands.isNotEmpty()) gaveUpIslands[card.raw.toString()]?.let { return it.reason }
        if (CardRouter.tier(card, IslandScripts.of(resources)) != CardTier.WEB_ISLAND) return null
        return IslandFrontend.reason(resources, card.type)
    }

    /** [view] goes to HA's frontend for [card], given up for [reason] ([gaveUpViews]). Main thread. */
    fun giveUpView(view: ViewConfig, card: CardConfig, reason: String) {
        VitroThreads.assertMain("IslandCoordinator.giveUpView")
        val key = viewKey(view)
        gaveUpViewCards.getOrPut(key) { HashSet() } += card.raw.toString()
        gaveUpViews[key] = WebFallback.Decision(reason, card.type)
    }

    /** Counts a loss of [card]'s page at [now]; the reason when that gives the card up ([gaveUpIslands]), else null. */
    fun countIslandLoss(card: CardConfig, now: Long): String? {
        VitroThreads.assertMain("IslandCoordinator.countIslandLoss")
        val key = card.raw.toString()
        // Given up already, yet built again (its view's key changed): its view goes now.
        gaveUpIslands[key]?.let { return it.reason }
        if (key in retriedIslands) {
            // Tried again by a Reload: each loss since counts, whatever the time or the Reloads between them.
            val losses = (retriedLosses[key] ?: 0) + 1
            if (losses < MAX_ISLAND_LOSSES) { retriedLosses[key] = losses; return null }
            retriedLosses.remove(key)
            Log.w(TAG, "Island ${logCardType(card.type)}: its page stopped $MAX_ISLAND_LOSSES times since Reload tried it again; HA's frontend draws it from now on")
            return giveUp(card, key)
        }
        val times = islandLosses.getOrPut(key) { ArrayDeque() }
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > ISLAND_LOSS_WINDOW_MS) times.removeFirst()
        while (times.size > MAX_ISLAND_LOSSES) times.removeFirst()
        if (times.size < MAX_ISLAND_LOSSES) return null
        islandLosses.remove(key)
        Log.w(TAG, "Island ${logCardType(card.type)}: its page stopped $MAX_ISLAND_LOSSES times within ${ISLAND_LOSS_WINDOW_MS / 60_000} min; handing it to HA's frontend")
        return giveUp(card, key)
    }

    private fun giveUp(card: CardConfig, key: String): String =
        "a `${card.type}` card whose island page stopped $MAX_ISLAND_LOSSES times in a row".also {
            gaveUpIslands[key] = WebFallback.Decision(it, card.type)
        }

    /** Clears island page-loss history and card/view give-ups, the retried ones too (another Home Assistant). */
    fun clearGiveUps() {
        VitroThreads.assertMain("IslandCoordinator.clearGiveUps")
        islandLosses.clear()
        gaveUpIslands.clear()
        gaveUpViews.clear()
        retriedIslands.clear()
        retriedLosses.clear()
        gaveUpViewCards.clear()
    }

    /**
     * Reload: each card given up is tried again (#1549), with its views, but once: one given up again since its retry
     * stays with HA's frontend, whoever presses Reload, an automation on a schedule included, so a card that crashes
     * its page costs its crashes once more, not on every reload (#1826): a retried card's losses since are counted
     * across Reloads ([retriedLosses]). Other cards' losses start over. A new page (the app's restart, or the activity
     * recreated: a locale or font scale change), an edit to the card, or another Home Assistant gives it its chances
     * afresh. A view stays with HA's frontend while one of its cards does ([gaveUpViewCards]), even one a conditional
     * card or auto-entities no longer shows: HA's frontend draws that view as well.
     */
    fun retryGiveUps() {
        VitroThreads.assertMain("IslandCoordinator.retryGiveUps")
        islandLosses.clear()
        val retry = gaveUpIslands.keys.filter { it !in retriedIslands }
        retriedIslands += retry
        retry.forEach { gaveUpIslands.remove(it) }
        val views = gaveUpViewCards.iterator()
        while (views.hasNext()) {
            val (view, cards) = views.next()
            cards.removeAll(retry.toSet())
            val decision = cards.firstNotNullOfOrNull { gaveUpIslands[it] }
            if (decision == null) { views.remove(); gaveUpViews.remove(view) } else gaveUpViews[view] = decision
        }
    }

    /**
     * Another Home Assistant: no island of this one's carries over (the caller closes the pool first), nor what its
     * islands' losses decided, and a report made under this one is dropped from now on ([serverGeneration]).
     */
    fun forgetServer() {
        clearGiveUps()
        serverGeneration++
    }

    // ---- The pool: islands a rebuild handed over, until its build takes them back ----

    /** [island], handed over by a tree leaving the view ([retireIslands]), waits for the rebuild under way. */
    fun pool(island: WebIslandCardView.Island) {
        VitroThreads.assertMain("IslandCoordinator.pool")
        islandPool.getOrPut(island.key) { ArrayDeque() }.addLast(island)
    }

    /** The island an earlier build of the card keyed [key] gave up, for its new build to take, or null. */
    fun adopt(key: String): WebIslandCardView.Island? {
        VitroThreads.assertMain("IslandCoordinator.adopt")
        val queue = islandPool[key] ?: return null
        val island = queue.removeFirstOrNull()
        if (queue.isEmpty()) islandPool.remove(key)
        return island
    }

    /** Closes every pooled island: no build took it back. */
    fun closePooled() {
        VitroThreads.assertMain("IslandCoordinator.closePooled")
        if (islandPool.isEmpty()) return
        val left = islandPool.values.flatten()
        islandPool.clear()
        left.forEach { it.close() }
    }

    /** Closes the pooled islands whose page is one of [pages] (gone): no build takes a dead page. */
    fun closePooledIn(pages: Set<Page>) {
        VitroThreads.assertMain("IslandCoordinator.closePooledIn")
        val pooled = islandPool.values.flatten().filter { it.page in pages }
        for (island in pooled) {
            islandPool[island.key]?.remove(island)
            if (islandPool[island.key]?.isEmpty() == true) islandPool.remove(island.key)
            island.close()
        }
    }

    /** The page is gone ([VitroView.closeIslands]): every island closes, and nothing is built again. */
    fun closeAll() {
        VitroThreads.assertMain("IslandCoordinator.closeAll")
        view.cancelPendingBuilds()
        view.dropBuiltViews(keepIslands = false)
        view.typedFields.forget()
        closePooled()
    }

    // ---- What the islands report ----

    /**
     * An island found its [card] drawing with elements of HA's frontend it lacks ([tags]), in the custom cards [owners]
     * (the island's own card, or one inside it): see [VitroView.cardNeedsFrontend].
     */
    fun cardNeedsFrontend(card: CardConfig, tags: List<String>, owners: List<String>, resources: List<LovelaceResource>) {
        VitroThreads.assertMain("IslandCoordinator.cardNeedsFrontend")
        var learned = false
        for (type in owners.ifEmpty { listOf(card.type) }) {
            if (IslandFrontend.record(resources, type, tags)) {
                learned = true
                Log.i(TAG, "Island ${logCardType(card.type)}: ${logCardType(type)} needs ${tags.size} HA frontend elements")
            }
        }
        // An inner card that doesn't go to an island where it stands alone (a native type) would blame no card: the
        // island's own card, then, so its view still leaves.
        if (WebFallback.cardReason(card) { learnedReason(it, resources) } == null && IslandFrontend.record(resources, card.type, tags)) learned = true
        // Nothing new (a page that says it again on a new bridge, or another island of the same card): the views that
        // need HA's frontend for it left when it was first learned, and a view built since goes there as it's built.
        if (learned) view.leaveForFrontend()
    }

    /**
     * An island's [card] threw on something its page doesn't have and drew nothing ([reason] says what): remembered for
     * the session as [cardNeedsFrontend] does, so every view with such a card goes to HA's frontend from now on.
     */
    fun cardFailedInIsland(card: CardConfig, reason: String, resources: List<LovelaceResource>) {
        VitroThreads.assertMain("IslandCoordinator.cardFailedInIsland")
        // Only what's new: a reason already learned sent its views to HA's frontend then (see [cardNeedsFrontend]).
        if (!IslandFrontend.recordReason(resources, card.type, reason)) return
        Log.w(TAG, "Island ${logCardType(card.type)}: handed to HA's frontend after a card failure")
        view.leaveForFrontend()
    }

    /**
     * A native auto-entities [card] matched a row Vitro doesn't draw natively ([reason]): the views whose matches now
     * need HA's frontend ([WebFallback.matchedRowsReason]) leave, the one on screen included. Posted, since the card
     * reports from its own build. Nothing is remembered: the view is decided again from the states each time it's
     * shown, so one whose matches are all native again comes back to Vitro.
     */
    /**
     * The SVG picture at [url] is one Vitro doesn't draw as HA does ([reason], recorded in
     * [dev.glassworks.engine.vitro.ui.SvgFallback]): the view on screen leaves if it holds it ([learnedReason]),
     * and every other view with it is decided as it's shown. Posted, as for [matchedNeedFrontend].
     */
    fun svgNeedsFrontend(url: String, reason: String) {
        Log.i(TAG, "SVG picture requires HA's frontend")
        view.mainHandler.post { view.leaveForFrontend() }
    }

    fun matchedNeedFrontend(card: CardConfig, reason: String) {
        Log.i(TAG, "${logCardType(card.type)}: matched rows require HA's frontend")
        view.mainHandler.post { view.leaveForFrontend() }
    }

    /** An island's [card] answered `getCardSize()` with [size]: see [VitroView.islandCardSize]. */
    fun islandCardSize(card: CardConfig, size: Double, generation: Int) {
        VitroThreads.assertMain("IslandCoordinator.islandCardSize")
        // A size an island of another Home Assistant reported, queued before [forgetServer]: not this one's card.
        if (generation != serverGeneration) return
        // The size the views were placed with already (a page that says it again on a new bridge): nothing to place.
        if (IslandCardSizes.size(card.raw) == size) return
        val v = view
        val cfg = v.dashboard
        val width = v.viewport.widthDp
        fun holds(c: ViewConfig) = c.cards.any { root -> v.holdsCard(root, card.raw.toString()) }
        val masonry = cfg?.views?.withIndex()?.filter { (i, c) -> v.viewCache[i] != null && v.isMasonry(c) && holds(c) }.orEmpty()
        // A read-only look at the states: this probe isn't a build, and mustn't note guesses for one in progress.
        val states = CardStates(v.store, haConfig = v.session?.haConfig?.invoke())
        val before = masonry.associate { (i, c) -> i to HaMasonry.place(c.cards, width, states, v.sidebar.docked).let { (p, n) -> p.toList() to n } }
        if (!IslandCardSizes.record(card.raw, size)) return
        for ((i, c) in masonry) {
            val after = HaMasonry.place(c.cards, width, states, v.sidebar.docked).let { (p, n) -> p.toList() to n }
            if (after == before[i]) continue
            Log.i(TAG, "View '${i + 1}': ${logCardType(card.type)} weighs $size (its getCardSize): its masonry columns are placed again")
            if (i == v.currentViewIndex && v.webViewIndex == null) v.renderView(i, forceRebuild = true, pushHistory = false, inPlace = true) else v.viewCache.staleViews += i
        }
    }

    companion object {
        /** How many times an island card's page may die within [ISLAND_LOSS_WINDOW_MS] before it is given up for. */
        const val MAX_ISLAND_LOSSES = 2
        const val ISLAND_LOSS_WINDOW_MS = 5 * 60_000L
    }
}
