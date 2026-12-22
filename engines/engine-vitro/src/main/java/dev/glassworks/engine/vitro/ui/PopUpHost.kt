/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.FrontendLinks
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * The Bubble Card pop-up open over the view on screen, at most one (#3362). The page's address says which: the view's
 * own address with the pop-up's `#hash`, as Bubble has it. Closing it takes the hash off the address ([onAddress]).
 *
 * Its cards are built as it opens and dropped as it closes, so a closed pop-up costs nothing. One Vitro can't draw as
 * Bubble does ([reason]) opens in Home Assistant's frontend instead, for that visit only ([FrontendLinks]). Main thread.
 */
internal class PopUpHost(private val owner: VitroView) {
    /** The page's address becomes the one given. */
    var onAddress: ((String) -> Unit)? = null

    private class Open(val view: Int, val hash: String, var sheet: BubblePopUpSheet, var content: View)

    private var open: Open? = null

    /** The view and pop-up the address asks for, shown once that view is built ([shown]). */
    private var asked: Pair<Int, String>? = null
    private var pageUrl: String? = null

    val sheet: BubblePopUpSheet? get() = open?.sheet

    /** The cards of the open pop-up, which follow the screen as the view's do. */
    val content: View? get() = open?.content

    /** The view the open pop-up is over, by its index. */
    val over: Int? get() = open?.view

    /** The hash the address of view [index] keeps while its pop-up is open or about to be. */
    fun hashOn(index: Int): String = asked?.takeIf { it.first == index }?.second.orEmpty()

    /** [url] as Back's history keeps it: a page left with its pop-up open comes back without it. */
    fun plain(url: String): String = if (open == null) url else FrontendLinks.withoutFragment(url)

    /** The pop-up of [view] that [url]'s fragment names, or null. */
    private fun named(view: ViewConfig, url: String?): BubblePopUp? = url?.let(FrontendLinks::fragmentOf)?.let { BubblePopUps.of(view)[it] }

    /** Whether Vitro itself opens the pop-up [url] names on [view]. */
    fun draws(view: ViewConfig, url: String?): Boolean = named(view, url)?.let { reason(view, it) == null } == true

    /** Why [popUp] opens in Home Assistant's frontend, or null when Vitro draws it with everything in it. */
    fun reason(view: ViewConfig, popUp: BubblePopUp): String? {
        val scripts = IslandScripts.of(owner.resourcesList)
        BubbleFallback.popUpReason(popUp, scripts, BubblePopUps.hashes(view))?.let { return it }
        // The view's own web cards stay open under the pop-up: both count.
        return IslandBudget.reason(
            IslandBudget.islandCount(view, scripts) + popUp.content.sumOf { IslandBudget.islandsIn(it, scripts) }, owner.islandBudget,
        )
    }

    /** The page is about to show [view] at [url]: its pop-up opens with it, and any other closes. */
    fun ask(view: ViewConfig, url: String?) {
        pageUrl = url
        asked = named(view, url)?.takeIf { reason(view, it) == null }?.let { view.index to it.hash }
        open?.let { if (asked != it.view to it.hash) drop(it) }
    }

    /** The address moved to [url] on [view], already on screen: a link to a pop-up opens it, and closes it when it's the one open. */
    fun follow(view: ViewConfig, url: String) {
        val was = open
        if (was != null && was.view == view.index && was.hash == named(view, url)?.hash) {
            pageUrl = url
            close()
            return
        }
        pageUrl = url
        asked = named(view, url)?.let { view.index to it.hash }
        if (asked == null) was?.sheet?.dismiss() else {
            was?.let(::drop)
            show(view)
        }
    }

    /** View [view] is on screen, from the cache or built again ([rebuilt]): the pop-up over it too. */
    fun shown(view: ViewConfig, rebuilt: Boolean) {
        val o = open
        if (asked?.first != view.index) return
        if (o == null) show(view) else if (rebuilt) replace(o, view)
    }

    /** Back, the close button, a swipe down or a tap outside. False when none is open. */
    fun close(): Boolean {
        val o = open?.takeUnless { it.sheet.dismissed } ?: return false
        asked = null
        pageUrl?.let { url -> FrontendLinks.withoutFragment(url).let { pageUrl = it; onAddress?.invoke(it) } }
        o.sheet.dismiss()
        return true
    }

    /** Gone at once, with nothing said about the address: its page is. */
    fun reset() {
        asked = null
        pageUrl = null
        open?.let(::drop)
    }

    /** Keys and TalkBack stay off the pop-up while a dialog is [over] it, and off the dashboard while it's open. */
    fun cover(over: Boolean) {
        val s = sheet ?: return
        s.descendantFocusability = if (over) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        s.importantForAccessibility = if (over) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /** Where the keys were on the dashboard as it opened: they go back there. Null for a touch. */
    private var focusBefore: View? = null

    private fun show(view: ViewConfig) {
        focusBefore = if (owner.isInTouchMode) null else owner.findFocus()
        put(view) {
            it.open()
            // As a dialog's: a keyboard lands in it, and TalkBack says its title.
            if (owner.openSheet == null) it.closeButton.requestFocus()
        }
    }

    /** The same pop-up from a new config or theme, where it was. */
    private fun replace(old: Open, view: ViewConfig) {
        val y = old.sheet.scrollOffset
        val at = owner.indexOfChild(old.sheet)
        remove(old, keepIslands = true)
        put(view, at) { it.scrollOffset = y }
        owner.closePooledIslands()
    }

    /** [at]: its place among the page's layers, else on top but for an open More Info. */
    private fun put(view: ViewConfig, at: Int = owner.openSheet?.let(owner::indexOfChild) ?: -1, then: (BubblePopUpSheet) -> Unit) {
        val popUp = asked?.second?.let { BubblePopUps.of(view)[it] } ?: return
        val theme = ThemeResolver.resolve(owner.themeCatalog, owner.darkMode, view.theme ?: owner.userThemeName, view.background)
        val base = owner.cardContext(theme, view.index, view.type)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return
        val hashes = FrontendLinks.popUpHashes(view, IslandScripts.of(owner.resourcesList))
        val ctx = VitroCardContext(base.session, base.scope.copy(popUpHashes = hashes, normalLines = !popUp.old))
        // A card in it that throws is HA's error card in its place ([buildCard]); the pop-up's own parts are guarded here.
        val built = owner.runGuarded("build") {
            val content = build(popUp, ctx)
            lateinit var made: Open
            val sheet = BubblePopUpSheet(ctx, popUp, content, onClose = { close() }, onClosed = { drop(made) })
            made = Open(view.index, popUp.hash, sheet, content)
            open = made
            owner.addView(sheet, at, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            owner.blockDashboardFocus(owner.openSheet != null)
            then(sheet)
            owner.updateIslandsShown()
            owner.updateCardsHidden()
        }
        if (built) return
        // The dashboard stays as it was, with its keys back: this may have been the open one's rebuild.
        Log.w(VitroView.TAG, "A pop-up couldn't be built")
        reset()
        owner.blockDashboardFocus(owner.openSheet != null)
    }

    /** New pop-ups hold a sections grid; an old one, the stack its cards were in: one under the other, 14 px apart. */
    private fun build(popUp: BubblePopUp, ctx: VitroCardContext): View {
        if (!popUp.old) return owner.buildSection(SectionConfig("grid", null, 1, popUp.content, emptyList()), ctx, span = 1, cardOffset = 0)
        val gap = (BubblePopUps.OLD_GAP * ctx.dp).toInt()
        return ExactStackColumn(owner.context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            for (card in popUp.content) {
                val v = owner.wrapVisibility(card, owner.buildCard(card, ctx, fillViewport = false), ctx)
                addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            }
        }
    }

    private fun drop(o: Open) {
        if (open !== o) return
        remove(o, keepIslands = false)
        owner.blockDashboardFocus(owner.openSheet != null)
        focusBefore?.takeIf { owner.openSheet == null && it.isShown && !it.isInTouchMode }?.requestFocus()
        focusBefore = null
    }

    private fun remove(o: Open, keepIslands: Boolean) {
        open = null
        owner.retireIslands(o.content, keepIslands)
        owner.removeView(o.sheet)
        releaseBuildListeners(o.content)
        owner.viewCache.cardsHidden.remove(o.content)
    }
}
