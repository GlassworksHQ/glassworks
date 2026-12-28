/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.compat.IslandScripts

/**
 * A [VitroView]'s keep-alive cache of built views: itself, the built trees by view index, in the order they were last
 * shown, the one shown last at the end ([shownAgain], [nextToEvict]); and what goes with each cached tree: its pinned
 * cards' frame ([overlayFrames]), whether it must be built again ([staleViews]), the scripts and report its build
 * worked out ([builtScripts], [builtReports]), and the hidden state its cards last heard ([cardsHidden]). Switching
 * back to a cached view shows its tree again instead of building it. [VitroView] owns one, for as long as it lives;
 * what adds a tree to it or drops one (VitroViewRouting.kt, VitroIslandHost.kt) keeps the side maps with it.
 *
 * Threading: main thread only, as the trees it holds; its changes check it ([VitroThreads], in tests).
 */
internal class ViewCache private constructor(private val trees: LinkedHashMap<Int, View>) : MutableMap<Int, View> by trees {
    constructor() : this(LinkedHashMap())

    override fun put(key: Int, value: View): View? {
        VitroThreads.assertMain("ViewCache.put")
        return trees.put(key, value)
    }

    override fun putAll(from: Map<out Int, View>) {
        VitroThreads.assertMain("ViewCache.putAll")
        trees.putAll(from)
    }

    override fun remove(key: Int): View? {
        VitroThreads.assertMain("ViewCache.remove")
        return trees.remove(key)
    }

    override fun clear() {
        VitroThreads.assertMain("ViewCache.clear")
        trees.clear()
    }

    // The live views, through which the trees can change too (an iterator's remove, retainAll): checked as they are
    // handed out. A lookup ([get], [containsKey]) isn't checked.
    override val keys: MutableSet<Int>
        get() {
            VitroThreads.assertMain("ViewCache.keys")
            return trees.keys
        }

    override val values: MutableCollection<View>
        get() {
            VitroThreads.assertMain("ViewCache.values")
            return trees.values
        }

    override val entries: MutableSet<MutableMap.MutableEntry<Int, View>>
        get() {
            VitroThreads.assertMain("ViewCache.entries")
            return trees.entries
        }

    /**
     * Cached views that hold a dead island ([islandPagesGone]): built again, not shown from the cache, next time.
     */
    val staleViews = HashSet<Int>()

    /**
     * The views whose sidebar's tab is the one shown ([SidebarTabsView]): HA keeps it in the page's history state, so
     * the view built again (a theme, a column count) shows the same tab.
     */
    val sidebarTabs = HashSet<String>()

    /** Each tabbed view's scroll on its content's tab and its sidebar's, kept as HA's `_toggleView` keeps them. */
    val sidebarScrolls = HashMap<String, IntArray>()

    /** Where each view that was dropped was scrolled, for when it's built again ([KeptViews]). */
    val droppedScrolls = HashMap<String, Int>()

    /** The text somebody had typed in a dropped view's cards and not sent, by the card ([KeptViews]). */
    val droppedDrafts = HashMap<String, Map<String, String>>()

    /** The dashboard was read again: which of some equal cards is whose now, nobody can tell, so their texts go. */
    fun keepSureDrafts() {
        for ((view, texts) in droppedDrafts.toList()) droppedDrafts[view] = texts.filterKeys(KeptViews::onlyOne)
    }

    /** What's typed in the views built now stays behind with them ([TypedFields]), until the next view is on screen. */
    var textsGo = false

    /**
     * The key [sidebarTabs] and [sidebarScrolls] keep [view] under: its `path`, else its title and place. A refresh
     * of the dashboard that moves its views doesn't hand one view's tab to another.
     */
    fun viewKey(view: dev.glassworks.engine.vitro.model.ViewConfig): String =
        view.path?.takeIf { it.isNotEmpty() } ?: "${view.title}#${view.index}"

    /** Another dashboard or server: its views start on the content's tab, at the top (a new page's history entry). */
    fun forgetViewState() {
        sidebarTabs.clear()
        sidebarScrolls.clear()
        droppedScrolls.clear()
        droppedDrafts.clear()
        textsGo = true
    }

    /** For each cached view, the scripts its islands could load when it was built ([IslandScripts]). */
    val builtScripts = HashMap<Int, IslandScripts>()

    /** Test probe for the per-card walk, separate from the cached set of icon names. */
    var onIconWalk: (() -> Unit)? = null

    /** For each cached view, custom cards built as web islands due to unreadable icon sets (#4356). */
    val builtIconWeb = HashMap<Int, List<IconWebCard>>()

    /**
     * For each cached view, what [finishBuild] reports about its config and scripts, worked out at its build, not
     * again each time its tab is shown.
     */
    val builtReports = HashMap<Int, BuiltViewReport>()

    /** For each cached view with pinned cards (card-mod `position: fixed`), their frame in [VitroView.overlayLayer]. */
    val overlayFrames = HashMap<Int, FrameLayout>()

    /** Each cached tree's hidden state as its cards last heard it ([updateCardsHidden]); a new tree's are shown. */
    val cardsHidden = java.util.WeakHashMap<View, Boolean>()

    /** [tree], view [index]'s cached tree, is shown again: it's now the view shown last ([nextToEvict] keeps it longest). */
    fun shownAgain(index: Int, tree: View) {
        VitroThreads.assertMain("ViewCache.shownAgain")
        remove(index)
        this[index] = tree
    }

    /**
     * The view to drop next to keep at most [MAX_CACHED_VIEWS] built: the one shown longest ago that is neither [keep] nor
     * the [home] view ([KeptViews.home]), or null when the cache is within it (or holds nothing else).
     */
    fun nextToEvict(keep: Int, home: Int? = null): Int? = if (size > MAX_CACHED_VIEWS) keys.firstOrNull { it != keep && it != home } else null

    companion object {
        /** How many built views stay alive at most ([nextToEvict]). */
        const val MAX_CACHED_VIEWS = 3
    }
}
