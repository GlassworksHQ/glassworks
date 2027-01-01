/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.cssVar
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.compat.CardModTemplate
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.DashboardConfig

/** `--ha-font-size-m`, `--ha-tile-info-primary-font-weight` and the like. */
private val SIZE_NAME = Regex("font-(size|weight)")

/** The title takes this one as the answer comes ([dev.glassworks.engine.vitro.cards.retitle]). */
private const val TITLE_ONLY = "ha-card-header-font-size"
private val VAR = Regex("""var\(\s*--([^\s,)]+)""")

private fun isSize(name: String) = SIZE_NAME.containsMatchIn(name) && name != TITLE_ONLY
private val PAGE_NAMES = PageSize.entries.map { it.variable } + PageWeight.entries.map { it.variable }

/**
 * The text sizes and weights that `card_mod` templates answered (#5488). Cards read theirs once, as they're built, and a
 * template's answer comes later. So its last ones are kept for as long as the page's session, and a card is built with
 * them. Where an answer changes one as it's drawn, the view is built again, once. Main thread.
 */
internal class CardModSizes {
    /** One template as Home Assistant is asked it: [config] and [view] only where its answer can depend on them. */
    data class Key(val template: String, val config: String, val view: Int)

    private val kept = object : LinkedHashMap<Key, Map<String, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Map<String, String>>) = size > MOST
    }

    /** The page whose views are built again, or null without one ([follow]). */
    internal var page: VitroView? = null
        private set

    /** Per view: its cards built with another size than their template answers now. Another card with the same template says nothing about them. */
    private val changed = HashMap<Int, MutableSet<Card>>()
    private val builtAt = HashMap<Int, Long>()

    /** Views where a card turned out to be a web card ([buildAgainAround]): built again as soon as nobody is at them. */
    private val leaving = LinkedHashSet<Int>()

    /** Those of them where it's in the open pop-up, which the view's build makes again with it: that waits for no dialog, but for a finger and for typing. */
    private val inPopUp = HashSet<Int>()
    private var dashboard: DashboardConfig? = null
    private val look = Runnable { look() }

    fun of(card: CardConfig, template: String, ctx: VitroCardContext): Card {
        val asks = CardModTemplate.named(template).isNotEmpty()
        val view = ctx.scope.build.viewIndex
        val key = Key(template, if (asks) card.source.toString() else "", if (asks) view else -1)
        return Card(key, ctx, kept[key].orEmpty())
    }

    /** What one card is built with: [vars] from the last answer, on top of [around]. */
    inner class Card(private val key: Key, private val around: VitroCardContext, val vars: Map<String, String>) {
        /** Home Assistant answered with [own], the card's custom properties as written. */
        fun answered(own: Map<String, String>) {
            val now = within(own)
            val sizes = sizesIn(own)
            if (sizes.isEmpty()) kept.remove(key) else kept[key] = sizes
            val view = around.scope.build.viewIndex
            // A view over the screensaver is built each time it opens.
            if (view < 0 || around.scope.beside != null) return
            val names = (vars.keys + sizes.keys).filterTo(HashSet(), ::isSize)
            if (names.isEmpty() || drawn(within(vars), names) == drawn(now, names)) changed[view]?.remove(this) else if (around.scope.gate?.outdated() != true) {
                if (dashboard !== page?.dashboard) forget()
                changed.getOrPut(view) { HashSet() }.add(this)
                lookIn(SETTLE_MS)
            }
        }

        private fun within(own: Map<String, String>) = VitroCardContext(around.session, around.scope.withLocalVars(own))

        /** The sizes and weights as cards read them: 14px over a page of 14 px is no change. */
        private fun drawn(ctx: VitroCardContext, names: Set<String>): List<Any?> =
            PageSize.entries.map(ctx::pageCssPx) + PageWeight.entries.map(ctx::pageWeight) + (names - PAGE_NAMES).sorted().map { ctx.cssVar(it) }
    }

    /**
     * The sizes in [own] as written, with what they name of it: another card's theme can give a `var()` in them another
     * value.
     */
    private fun sizesIn(own: Map<String, String>): Map<String, String> {
        val sizes = LinkedHashMap<String, String>()
        fun take(name: String) {
            if (name in sizes) return
            val value = own[name] ?: return
            sizes[name] = value
            VAR.findAll(value).forEach { take(it.groupValues[1]) }
        }
        own.keys.filter(::isSize).forEach(::take)
        return sizes
    }

    /** A card of view [index] is a web card from now on. */
    fun leaves(index: Int, popUp: Boolean) {
        if (dashboard !== page?.dashboard) forget()
        if (popUp) inPopUp += index
        if (leaving.add(index)) lookIn(LEAVE_TOGETHER_MS)
    }

    /** All of view [index] is being built, with the last answers: its cards of before are gone. */
    fun buildStarted(index: Int) {
        changed.remove(index)
        leaving.remove(index)
        inPopUp.remove(index)
    }

    /** Another dashboard has other views. */
    private fun forget() {
        dashboard = page?.dashboard
        changed.clear()
        leaving.clear()
        inPopUp.clear()
        builtAt.clear()
    }

    private fun letGo() {
        page?.mainHandler?.removeCallbacks(look)
        forget()
        page = null
    }

    private fun lookIn(ms: Long) {
        val handler = page?.mainHandler ?: return
        handler.removeCallbacks(look)
        handler.postDelayed(look, ms)
    }

    private fun look() {
        val page = page?.takeIf { it.session?.cardModSizes === this } ?: return forget()
        changed.values.removeAll { it.isEmpty() }
        if (dashboard !== page.dashboard) return forget()
        val views = page.dashboard?.views?.indices ?: return forget()
        changed.keys.retainAll { it in views }
        leaving.retainAll { it in views }
        if (changed.isEmpty() && leaving.isEmpty()) return
        val popUp = leaving.firstOrNull { it in inPopUp && page.popUps.over == it && page.popUps.showing }
        if ((if (popUp != null) atIt(page) else inUse(page)) || page.scheduler.building != null || page.scheduler.hasDeferredRebuild) return lookIn(BUSY_MS)
        val now = SystemClock.uptimeMillis()
        fun build(index: Int) {
            // Off the screen it's only dropped.
            changed.remove(index)
            leaving.remove(index)
            inPopUp.remove(index)
            builtAt[index] = now
            page.keptViews.remember(index)
            page.buildAgain(index)
        }
        (popUp ?: leaving.firstOrNull())?.let { index ->
            page.islands.forgetVerdicts()
            build(index)
            return if (changed.isEmpty() && leaving.isEmpty()) Unit else lookIn(BUSY_MS)
        }
        // A template that answers another size all the time doesn't build its view all the time.
        val (due, later) = changed.keys.partition { now - (builtAt[it] ?: -APART_MS) >= APART_MS }
        due.firstOrNull()?.let(::build)
        if (due.size > 1) lookIn(BUSY_MS) else later.minOfOrNull { APART_MS - (now - builtAt.getValue(it)) }?.let(::lookIn)
    }

    /** Somebody would lose what they're at: a finger on a card, a menu or a dialog over it, a half-typed word. */
    private fun inUse(page: VitroView) = atIt(page) || page.sheetOpen || OpenDialogs.any(page) || OpenWindows.holdsCards(page)
    private fun atIt(page: VitroView) = page.session?.stateDraws?.fingerOn == true || page.typedWithin(TYPED_MS)

    companion object {
        /** [view]'s session is [now] instead of [before]. A view beside the page ([IdleBlock]) shares the page's, and isn't it. */
        fun follow(view: VitroView, before: VitroSession?, now: VitroSession?) {
            if (view.context is BesideContext) return
            if (before !== now) before?.cardModSizes?.let { if (it.page === view) it.letGo() }
            now?.cardModSizes?.page = view
        }

        private const val MOST = 200

        /** The answers of a view's cards come one after the other. */
        private const val SETTLE_MS = 300L
        private const val LEAVE_TOGETHER_MS = 150L
        private const val BUSY_MS = 500L
        private const val TYPED_MS = 10_000L
        private const val APART_MS = 30_000L
    }
}

/** [card], of build [of], is a web card from now on (its scripts need a browser): its view is built again with it, once for all that say so together. */
internal fun buildAgainAround(card: android.view.View, of: ViewBuildTag) {
    val around = generateSequence(card.parent) { it.parent }.toList()
    val page = around.firstOrNull { it is VitroView } as VitroView? ?: return
    val session = page.session ?: return
    // A view beside the page ([IdleBlock]) has no web cards: it's read again, and its owner hears why it goes.
    session.viewReads[page]?.let { return it() }
    if (session.cardModSizes.page !== page) return
    // On the shelf: the dashboard is made anew when somebody opens it again.
    if (of.viewIndex >= 0 && of.walkGen != page.walkGen()) return page.keptViews.shelf.evictIf { it.walkGen == of.walkGen }
    page.islands.forgetVerdicts()
    val popUp = page.popUps.content
    session.cardModSizes.leaves(if (of.viewIndex < 0) page.currentViewIndex else of.viewIndex, popUp != null && around.any { it === popUp })
}

/** Builds view [index] again: now if it's on screen, else its cached tree is dropped for the next visit. */
internal fun VitroView.buildAgain(index: Int) {
    if (currentViewIndex == index) return renderView(index, forceRebuild = true, pushHistory = false, inPlace = true)
    val wasPrepared = index in viewCache.preparedViews
    keptViews.remember(index)
    dropView(index, keepIslands = false)
    if (wasPrepared) idlePreparer.onPreparedDropped()
}
