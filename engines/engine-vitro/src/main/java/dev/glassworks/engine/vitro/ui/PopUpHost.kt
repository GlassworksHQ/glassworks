/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.FrontendLinks
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text

/**
 * The Bubble Card pop-up open over the view on screen, at most one (#3362). The page's address says which: the view's
 * own address with the pop-up's `#hash`, as Bubble has it. Closing it takes the hash off the address ([onAddress]).
 *
 * Its cards are built as it opens ([PopUpCards]) and dropped as it closes, so a closed pop-up costs nothing. One Vitro can't draw as
 * Bubble does ([reason]) opens in Home Assistant's frontend instead, for that visit only ([FrontendLinks]). Main thread.
 */
internal class PopUpHost(private val owner: VitroView) {
    /** The page's address becomes the one given. */
    var onAddress: ((String) -> Unit)? = null

    private class Open(
        val view: Int, val viewPath: String?, val hash: String, val sheet: BubblePopUpSheet, val cards: PopUpCards,
        val config: BubblePopUp, val ctx: VitroCardContext, val resources: List<LovelaceResource>, val icons: List<IconWebCard>,
        var openActionFired: Boolean = false,
        var closeActionFired: Boolean = false,
        var autoClose: Runnable? = null,
    ) {
        val autoCloseMs: Long = BubblePopUps.autoCloseMs(config.card.raw)
    }

    private var open: Open? = null
    private var inOpenAction = false
    private val openActionTrail = LinkedHashSet<String>()

    /** The view and pop-up the address asks for, shown once that view is built ([shown]). */
    private var asked: Pair<Int, String>? = null
    private var pageUrl: String? = null

    val sheet: BubblePopUpSheet? get() = open?.sheet

    /** One is open for [close] to close: not one that's already sliding away. */
    val showing: Boolean get() = open?.sheet?.dismissed == false

    /** The cards of the open pop-up, which follow the screen as the view's do. */
    val content: View? get() = open?.cards?.view

    /** The settings can arrive after the pop-up that requested them has opened. */
    fun openCardReason(view: ViewConfig): String? {
        val current = open?.takeIf { it.view == view.index && showing } ?: return null
        return newerCardReason(current.config)
    }

    private fun newerCardReason(popUp: BubblePopUp) =
        NewerCards.popUpReason(popUp.content, owner.session?.haConfig?.invoke(), owner.session?.energyResources)

    /** The view the open pop-up is over, by its index. */
    val over: Int? get() = open?.view

    /** The hash the address of view [index] keeps while its pop-up is open or about to be. */
    fun hashOn(index: Int): String = if (asked?.first == index) pageUrl?.let(FrontendLinks::fragmentOf).orEmpty() else ""

    /** [url] as Back's history keeps it: a page left with its pop-up open comes back without it. */
    fun plain(url: String): String = if (open == null) url else FrontendLinks.withoutFragment(url)

    /** The pop-up of [view] that [url]'s fragment names, or null. */
    private fun named(view: ViewConfig, url: String?): BubblePopUp? {
        val hash = url?.let(FrontendLinks::fragmentOf) ?: return null
        val popUps = BubblePopUps.of(view)
        return popUps[hash] ?: popUps.values.lastOrNull { FrontendLinks.matchesPopUpHash(hash, it.hash) }
    }

    // The view can predate get_config. Check the current release and theme even for a link on the same view.
    private fun drawable(view: ViewConfig, url: String?) = named(view, url)?.takeIf { reason(view, it) == null }

    /** Whether Vitro itself opens the pop-up [url] names on [view]. */
    fun draws(view: ViewConfig, url: String?): Boolean = drawable(view, url) != null

    /** Use the same native pop-ups for plain links as for a navigation action on this view. */
    fun linkHashes(view: ViewConfig): Set<String> =
        FrontendLinks.popUpHashes(view, IslandScripts.of(owner.resourcesList)) {
            BubblePopUps.of(view).values.mapNotNullTo(LinkedHashSet()) { if (reason(view, it) == null) it.hash else null }
        }

    /** Each pop-up's cards the theme has a say in, whose last answer is kept with them: a pop-up lives as long as its view's config. */
    private val themedIn = java.util.WeakHashMap<BubblePopUp, Pair<IslandScripts, ThemedBubbles>>()

    /** Why [popUp] opens in Home Assistant's frontend, or null when Vitro draws it with everything in it. */
    fun reason(view: ViewConfig, popUp: BubblePopUp): String? {
        val scripts = IslandScripts.of(owner.resourcesList)
        BubbleFallback.popUpReason(popUp, scripts, BubblePopUps.hashes(view))?.let { return it }
        newerCardReason(popUp)?.let { return it }
        // Keep an open pop-up's route until its config or resources change.
        val iconRoute = route(popUp, scripts)
        iconRoute.fallback?.let { return it.reason }
        bubblePopUpReason(owner.viewTheme(view), popUp)?.let { return it }
        // The view's own web cards stay open under the pop-up: both count.
        val inside = (themedIn[popUp]?.takeIf { it.first == scripts } ?: (scripts to ThemedBubbles.of(popUp, scripts)).also { themedIn[popUp] = it }).second
        val viewThemed = owner.bubbleWebCards(view)
        val popThemed = owner.bubbleWebCards(view, inside)
        val viewIcons = if (owner.viewCache[view.index] != null && owner.dashboard?.views?.getOrNull(view.index) === view)
            owner.viewCache.builtIconWeb[view.index].orEmpty() else owner.iconSetRoute(view, scripts).islands
        val viewIconIslands = viewIcons.count { ic -> viewThemed.none { it.card === ic.card } }
        val popIconIslands = iconRoute.islands.count { ic -> popThemed.none { it.card === ic.card } }
        return owner.webCardReason(
            IslandBudget.islandCount(view, scripts) + popUp.content.sumOf { IslandBudget.islandsIn(it, scripts) },
            viewThemed.size + popThemed.size, scripts, viewIconIslands + popIconIslands,
        )?.reason
    }

    /** The page is about to show [view] at [url]: its pop-up opens with it, and any other closes. */
    fun ask(view: ViewConfig, url: String?): Boolean {
        val targetHash = named(view, url)?.hash
        if (inOpenAction && targetHash != null && (targetHash in openActionTrail || openActionTrail.size >= MAX_OPEN_CHAIN)) {
            return false
        }
        if (!inOpenAction) openActionTrail.clear()
        pageUrl = url
        asked = drawable(view, url)?.let { view.index to it.hash }
        open?.let { current ->
            val samePopUp = asked != null && current.hash == asked?.second &&
                (current.view == asked?.first || (current.viewPath != null && current.viewPath == view.path))
            if (!samePopUp) drop(current)
        }
        return asked != null
    }

    /** The address moved to [url] on [view], already on screen: a link to a pop-up opens it, and closes it when it's the one open. */
    fun follow(view: ViewConfig, url: String) {
        val targetHash = named(view, url)?.hash
        if (inOpenAction && targetHash != null && (targetHash in openActionTrail || openActionTrail.size >= MAX_OPEN_CHAIN)) {
            return
        }
        if (!inOpenAction) openActionTrail.clear()
        val was = open
        if (was != null && was.view == view.index && was.hash == targetHash) {
            pageUrl = url
            close()
            return
        }
        pageUrl = url
        asked = drawable(view, url)?.let { view.index to it.hash }
        if (asked == null) was?.let { dismiss(it, runCloseAction = true) } else {
            was?.let(::drop)
            show(view)
        }
    }

    /** View [view] is on screen, from the cache or built again ([rebuilt]): the pop-up over it too. */
    fun shown(view: ViewConfig, rebuilt: Boolean) {
        val o = open
        prepareLater(view)
        if (asked?.first != view.index) return
        if (o == null) show(view) else if (rebuilt) replace(o, view)
    }

    /** Back, the close button, a swipe down, a tap outside, `auto_close` or `close_on_click`. False when none is open. */
    fun close(): Boolean {
        val o = open?.takeUnless { it.sheet.dismissed } ?: return false
        openActionTrail.clear()
        asked = null
        pageUrl?.let { url -> FrontendLinks.withoutFragment(url).let { pageUrl = it; onAddress?.invoke(it) } }
        dismiss(o, runCloseAction = true)
        return true
    }

    /** It slides away, and what isn't made of it yet never is. */
    private fun dismiss(o: Open, runCloseAction: Boolean) {
        cancelAutoClose(o)
        if (runCloseAction) runCloseAction(o)
        o.cards.cancel()
        o.sheet.dismiss()
    }

    /** Gone at once, with nothing said about the address: its page is. */
    fun reset() {
        asked = null
        pageUrl = null
        openActionTrail.clear()
        owner.removeCallbacks(preparing)
        open?.let(::drop)
    }

    /** Page detached from window: stop timers so nothing keeps the view alive. */
    fun onDetached() {
        owner.removeCallbacks(preparing)
        open?.let(::cancelAutoClose)
    }

    private var prepared = false

    /** Tests: told which pop-up's sheet was made ahead. */
    internal var onPrepared: ((BubblePopUp) -> Unit)? = null

    /** A finger is on the page, and where the view was scrolled to at the last look: making a sheet waits for both to rest. */
    private var touched = false
    private var scrolledTo = -1
    private val busy: Boolean get() = touched || (owner.currentScroll()?.scrollY ?: 0) != scrolledTo
    private val preparing: Runnable = Runnable {
        if (busy) lookAgain() else Looper.myQueue().addIdleHandler { if (busy) lookAgain() else prepare(); false }
    }
    private fun lookAgain() {
        scrolledTo = owner.currentScroll()?.scrollY ?: 0
        owner.postDelayed(preparing, REST_MS)
    }

    /** Every touch on the page, before it goes to a card. */
    fun onTouch(ev: MotionEvent) {
        touched = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
    }

    /**
     * The first pop-up a panel opens would also load the sheet's code, its icons and its text styles, a sixth of a second
     * on a wall panel (#3596). So one is made, without its cards, once [view] has been on screen for a while, and dropped.
     */
    private fun prepareLater(view: ViewConfig) {
        owner.removeCallbacks(preparing)
        if (!prepared && view.popUps.isNotEmpty()) owner.postDelayed(preparing, PREPARE_MS)
    }

    private fun prepare() {
        val view = owner.dashboard?.views?.getOrNull(owner.currentViewIndex) ?: return
        if (prepared || open != null || !owner.isAttachedToWindow || owner.width == 0) return
        val popUp = view.popUps.values.firstOrNull { reason(view, it) == null } ?: return
        prepared = true
        owner.runGuarded("build") {
            val ctx = context(view, popUp) ?: return@runGuarded
            val sheet = BubblePopUpSheet(ctx, popUp, View(owner.context), onClose = {}, onClosed = {})
            sheet.measure(View.MeasureSpec.makeMeasureSpec(owner.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(owner.height, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, owner.width, owner.height)
            releaseBuildListeners(sheet)
            onPrepared?.invoke(popUp)
        }
    }

    private fun route(popUp: BubblePopUp, scripts: IslandScripts, previous: Open? = open): IconSetRoute =
        previous?.takeIf { it.config === popUp && it.resources === owner.resourcesList }
            ?.let { IconSetRoute(null, it.icons) } ?: owner.iconSetPopUpRoute(popUp, scripts)

    /** What the cards of [popUp] and its own parts are drawn with. */
    private fun context(view: ViewConfig, popUp: BubblePopUp, iconWeb: List<IconWebCard> = emptyList()): VitroCardContext? {
        val theme = owner.viewTheme(view)
        val base = owner.cardContext(theme, view.index, view.type)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return null
        val hashes = linkHashes(view)
        val build = if (iconWeb.isEmpty()) base.scope.build else base.scope.build.copy(iconWebCards = iconWeb.map { it.card })
        // Bubble 3.4.3 keeps the shell in its card's shadow root (pop-up/create.js:479 and
        // helpers.js:1885), or the original stack. Its own CSS grid adds no hui-grid-section.
        val scope = base.scope.copy(popUpHashes = hashes, normalLines = !popUp.old, build = build)
        return VitroCardContext(base.session, if (popUp.inGridSection) scope.inGridSection() else scope)
    }

    /** Keys and TalkBack stay off the pop-up while a dialog is [over] it, and off the dashboard while it's open. */
    fun cover(over: Boolean) {
        val s = sheet ?: return
        s.descendantFocusability = if (over) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        s.importantForAccessibility = if (over) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (!over) open?.let(::resetAutoClose)
    }

    /** Where the keys were on the dashboard as it opened: they go back there. Null for a touch. */
    private var focusBefore: View? = null

    private fun show(view: ViewConfig) {
        focusBefore = if (owner.isInTouchMode) null else owner.findFocus()
        put(view, slides = true) { made ->
            made.sheet.open {
                made.cards.finish()
                owner.recheckPopUpCameras()
                if (open === made && made.sheet.alive) {
                    armAutoClose(made)
                    runOpenAction(made)
                }
            }
            // As a dialog's: a keyboard lands in it, and TalkBack says its title.
            if (owner.openSheet == null) made.sheet.closeButton.requestFocus()
        }
    }

    /** The same pop-up from a new config or theme, where it was, with the text typed in it. */
    private fun replace(old: Open, view: ViewConfig) {
        val y = old.sheet.scrollOffset
        val at = owner.indexOfChild(old.sheet)
        val wasOpenFired = old.openActionFired
        val wasCloseFired = old.closeActionFired
        owner.typedFields.across(old.sheet) {
            remove(old, keepIslands = true)
            put(view, slides = false, at, old) { made ->
                made.openActionFired = wasOpenFired
                made.closeActionFired = wasCloseFired
                made.sheet.scrollOffset = y
                if (wasOpenFired) armAutoClose(made)
            }
            open?.sheet
        }
        owner.closePooledIslands()
    }

    /** [slides]: it opens now, and what a tap has no time to make comes after the slide ([PopUpCards]). [at]: its place among the page's layers, else on top but for an open More Info. */
    private fun put(view: ViewConfig, slides: Boolean, at: Int = owner.openSheet?.let(owner::indexOfChild) ?: -1, previous: Open? = null, then: (Open) -> Unit) {
        val began = SystemClock.uptimeMillis()
        val popUp = asked?.second?.let { BubblePopUps.of(view)[it] } ?: return
        val scripts = IslandScripts.of(owner.resourcesList)
        val icons = route(popUp, scripts, previous).islands
        val ctx = context(view, popUp, icons) ?: return
        val themedWeb = owner.bubbleWebCards(view, ThemedBubbles.of(popUp, scripts))
        val canHostCameraOrWeb = icons.isNotEmpty() || themedWeb.isNotEmpty() ||
            popUp.content.any { cardCanHostCameraOrWeb(it, scripts) }
        // A card in it that throws is HA's error card in its place ([buildCard]); the pop-up's own parts are guarded here.
        val built = owner.runGuarded("build") {
            val look = BubbleLook.of(ctx, popUp.card)
            val cards = PopUpCards.of(owner, popUp, ctx, look)
            lateinit var made: Open
            val sheet = BubblePopUpSheet(
                ctx, popUp, cards.view,
                onClose = { close() },
                onClosed = { drop(made) },
                aside = { owner.sidebar.inset },
                look = look,
                canHostCameraOrWeb = canHostCameraOrWeb,
                slideLayerBudget = owner.viewCache.layerBudgets[view.index],
                onInteraction = { resetAutoClose(made) },
                onAttached = { if (open === made && made.openActionFired && !made.sheet.dismissed) armAutoClose(made) },
                onDetached = { cancelAutoClose(made) },
            )
            made = Open(view.index, view.path, popUp.hash, sheet, cards, popUp, ctx, owner.resourcesList, icons)
            open = made
            if (slides) cards.makeFirst(began) else cards.makeAll()
            owner.addView(sheet, at, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).also { it.applySidebarInset(owner) })
            owner.blockDashboardFocus(owner.openSheet != null)
            then(made)
            owner.updateIslandsShown()
            owner.updateCardsHidden()
        }
        if (built) return
        // The dashboard stays as it was, with its keys back: this may have been the open one's rebuild.
        Log.w(VitroView.TAG, "A pop-up couldn't be built")
        reset()
        owner.blockDashboardFocus(owner.openSheet != null)
    }

    private fun armAutoClose(o: Open) {
        cancelAutoClose(o)
        if (o.autoCloseMs <= 0L || open !== o || !o.sheet.alive) return
        val run = Runnable {
            o.autoClose = null
            if (open !== o || !o.sheet.alive) return@Runnable
            if (busyForAutoClose(o)) armAutoClose(o) else close()
        }
        o.autoClose = run
        o.ctx.main.postDelayed(run, o.autoCloseMs)
    }

    private fun resetAutoClose(o: Open) {
        if (o.autoClose != null && open === o && o.sheet.alive) armAutoClose(o)
    }

    private fun cancelAutoClose(o: Open) {
        o.autoClose?.let(o.ctx.main::removeCallbacks)
        o.autoClose = null
    }

    private fun busyForAutoClose(o: Open): Boolean =
        touched || owner.openSheet != null || OpenWindows.hasModalDialog(owner) ||
            OpenWindows.holdsCards(owner) || o.sheet.findFocus() is android.widget.EditText

    private fun runOpenAction(o: Open) {
        if (o.openActionFired) return
        o.openActionFired = true
        val action = BubblePopUps.lifecycleAction(o.config.card.raw, "open_action") ?: return
        val prev = inOpenAction
        inOpenAction = true
        openActionTrail += o.hash
        try {
            o.ctx.performAction(action, o.config.card.entity)
        } finally {
            inOpenAction = prev
        }
    }

    private fun runCloseAction(o: Open) {
        if (o.closeActionFired) return
        o.closeActionFired = true
        val action = BubblePopUps.lifecycleAction(o.config.card.raw, "close_action") ?: return
        o.ctx.performAction(action, o.config.card.entity)
    }

    private fun drop(o: Open) {
        if (open !== o) return
        remove(o, keepIslands = false)
        owner.blockDashboardFocus(owner.openSheet != null)
        focusBefore?.takeIf { owner.openSheet == null && it.isShown && !it.isInTouchMode }?.requestFocus()
        focusBefore = null
    }

    private fun remove(o: Open, keepIslands: Boolean) {
        cancelAutoClose(o)
        open = null
        o.cards.cancel()
        owner.retireIslands(o.cards.view, keepIslands)
        owner.removeView(o.sheet)
        releaseBuildListeners(o.cards.view)
        owner.viewCache.cardsHidden.remove(o.cards.view)
    }

    private companion object {
        /** After a view is shown: its first pictures, history and late states are in by then. */
        const val PREPARE_MS = 2_000L

        /** A page that hasn't scrolled for this long isn't scrolling: a fling moves it every frame. */
        const val REST_MS = 250L

        /** Cap chained `open_action` pop-up hops so circular configs cannot loop. */
        const val MAX_OPEN_CHAIN = 4

        // Horizon can choose a web card at build time, and a later template answer can replace a native Bubble.
        private val CAMERA_OR_WEB_TYPES = setOf("iframe", "webpage", "picture-entity", "picture-glance", "picture-elements", "custom:horizon-card")

        private fun cardCanHostCameraOrWeb(card: CardConfig, scripts: IslandScripts): Boolean {
            if (card.type in CAMERA_OR_WEB_TYPES || CardRouter.tier(card, scripts) == CardTier.WEB_ISLAND) return true
            if (card.type == "custom:bubble-card" && card.raw.text("styles")?.contains("{%") == true) return true
            if (card.type == "area" && AreaCardConfig.displayType(card.raw) == "camera") return true
            if (card.entity?.startsWith("camera.") == true || card.raw.text("camera_image") != null || card.raw.text("camera_view") == "live") return true
            // Includes the cards generated by auto-entities and entity-filter before any entities match.
            return CardRouter.producedCards(card, perEntity = false).any { cardCanHostCameraOrWeb(it.value, scripts) }
        }
    }
}
