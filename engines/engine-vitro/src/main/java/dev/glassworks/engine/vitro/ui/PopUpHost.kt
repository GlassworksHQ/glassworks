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
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.vitro.FrontendLinks
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import java.lang.ref.WeakReference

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
        val view: Int, val viewPath: String?, val dashboardKey: String?, val hash: String, val sheet: BubblePopUpSheet, val cards: PopUpCards,
        val config: BubblePopUp, val ctx: VitroCardContext, val resources: List<LovelaceResource>, val icons: List<IconWebCard>,
        val dashboard: DashboardConfig?,
    ) {
        val autoCloseMs: Long = BubblePopUps.autoCloseMs(config.card.raw)
        var ready: Boolean = false
        var settling: Boolean = false
        var openActionFired: Boolean = false
        var closeActionFired: Boolean = false
        var runCloseActionOnFinish: Boolean = false
        var autoClose: Runnable? = null
        var lastTypedField: WeakReference<EditText>? = null
        var lastTypedText: String? = null
    }

    private var open: Open? = null
    private var lifecycleGeneration = 0L
    private var pendingCloseAction: Runnable? = null
    private val actionOpenTrail = LinkedHashSet<String>()
    private var actionOpensWithoutTouch = 0
    private var actionOpenAt = 0L

    private val popUpVisible: Boolean
        get() = owner.dashboardShown && owner.activityShown && !owner.cover.covered && !owner.cover.dark && owner.isAttachedToWindow

    private fun dashboardKeyOf(url: String?): String? {
        val plain = url?.let(FrontendLinks::withoutFragment) ?: return null
        val origin = OAuth.origin(plain).orEmpty()
        val dash = LovelaceParser.parseRoute(plain).first.orEmpty()
        return "$origin/$dash"
    }

    private fun cancelPendingCloseAction() {
        pendingCloseAction?.let {
            owner.removeCallbacks(it)
            open?.ctx?.main?.removeCallbacks(it)
        }
        pendingCloseAction = null
    }

    private fun clearActionLoopState() {
        actionOpenTrail.clear()
        actionOpensWithoutTouch = 0
        actionOpenAt = 0L
    }

    private fun expireActionLoopState(now: Long = SystemClock.uptimeMillis()) {
        if (actionOpenTrail.isNotEmpty() && now - actionOpenAt > OPEN_CHAIN_WINDOW_MS) clearActionLoopState()
    }

    private fun blockActionLoop(targetHash: String?, url: String?): Boolean {
        expireActionLoopState()
        if (targetHash == null || actionOpenTrail.isEmpty()) return false
        if (targetHash !in actionOpenTrail && actionOpensWithoutTouch < MAX_OPEN_CHAIN) return false
        // Keep page address and visible pop-up in sync (VitroEngine moves the address before follow).
        val current = open?.takeUnless { it.sheet.dismissed }
        if (url != null) {
            val base = FrontendLinks.withoutFragment(if (current != null) pageUrl ?: url else url)
            val keep = base + current?.hash.orEmpty()
            pageUrl = keep
            if (keep != url) onAddress?.invoke(keep)
        }
        return true
    }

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
        if (blockActionLoop(targetHash, url)) return false
        pageUrl = url
        asked = drawable(view, url)?.let { view.index to it.hash }
        val nextDash = dashboardKeyOf(url)
        open?.let { current ->
            val samePopUp = !current.sheet.dismissed && asked != null && current.hash == asked?.second &&
                current.dashboardKey == nextDash &&
                (current.view == asked?.first || (current.viewPath != null && current.viewPath == view.path))
            if (samePopUp) {
                current.closeActionFired = false // back before the page it had [leave]d for was there
            } else {
                // An edited dashboard can move its view to another place: nobody left it then.
                if (owner.dashboard === current.dashboard && view.index != current.view) leave(current, url)
                current.runCloseActionOnFinish = false
                drop(current)
            }
        }
        return asked != null
    }

    /** The address moved to [url] on [view], already on screen: a link to a pop-up opens it, and closes it when it's the one open. */
    fun follow(view: ViewConfig, url: String) {
        val targetHash = named(view, url)?.hash
        if (blockActionLoop(targetHash, url)) return
        val was = open
        if (was != null && !was.sheet.dismissed && was.view == view.index && was.hash == targetHash) {
            pageUrl = url
            close()
            return
        }
        pageUrl = url
        asked = drawable(view, url)?.let { view.index to it.hash }
        if (asked == null) {
            was?.takeUnless { it.sheet.dismissed }?.let { dismiss(it, runCloseAction = true) }
        } else {
            cancelPendingCloseAction()
            lifecycleGeneration++
            was?.let {
                it.runCloseActionOnFinish = false
                drop(it)
            }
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

    /** Back, the close button, a swipe down, a tap outside or `auto_close`. False when none is open. */
    fun close(): Boolean {
        val o = open?.takeUnless { it.sheet.dismissed } ?: return false
        clearActionLoopState()
        asked = null
        pageUrl?.let { url -> FrontendLinks.withoutFragment(url).let { pageUrl = it; onAddress?.invoke(it) } }
        dismiss(o, runCloseAction = true)
        return true
    }

    /**
     * The page goes to [url], from dashboard [shown]. When that's away from the pop-up's view, an old one runs its
     * `close_action`, as Bubble does before Home Assistant takes the view off the page (cards/pop-up/helpers.js:3102 and 2875).
     * A standalone one's waits for a slide that going away cuts short (helpers.js:3156). Not [runs]: never for this opening.
     */
    fun leave(url: String, shown: String?, runs: Boolean) {
        val o = open ?: return
        val view = owner.dashboard?.views?.getOrNull(o.view) ?: return
        if (FrontendLinks.targetsView(url, view, owner.dashboard, owner.currentUserId(), shown)) return
        if (runs) leave(o, url) else o.closeActionFired = true
    }

    private fun leave(o: Open, url: String?) {
        if (o.sheet.dismissed || !o.config.old) return
        // `hasIncomingPopupNavigation`: Bubble knows the pop-ups of the view being left, and no others.
        val hash = url?.let(FrontendLinks::fragmentOf)
        val known = owner.dashboard?.views?.getOrNull(o.view)?.let(BubblePopUps::of)?.values.orEmpty()
        if (hash != null && known.any { FrontendLinks.matchesPopUpHash(hash, it.hash) }) return
        runCloseAction(o, leaving = true)
    }

    /** It slides away, and what isn't made of it yet never is. */
    private fun dismiss(o: Open, runCloseAction: Boolean) {
        cancelAutoClose(o)
        cancelPendingCloseAction()
        if (runCloseAction && o.config.old) {
            // Legacy pop-ups run close_action synchronously on close (cards/pop-up/helpers.js:2875).
            runCloseAction(o)
        } else if (runCloseAction) {
            // Standalone pop-ups wait until the exit slide completes plus one frame (helpers.js:1761,1775).
            o.runCloseActionOnFinish = true
        }
        o.cards.cancel()
        o.sheet.dismiss()
    }

    /** Gone at once, with nothing said about the address: its page is. */
    fun reset() {
        asked = null
        pageUrl = null
        touched = false
        clearActionLoopState()
        cancelPendingCloseAction()
        lifecycleGeneration++
        owner.removeCallbacks(preparing)
        open?.let {
            it.runCloseActionOnFinish = false
            drop(it)
        }
    }

    /** Page detached from window: stop timers and clear touch state so nothing keeps the view alive. */
    fun onDetached() {
        touched = false
        owner.removeCallbacks(preparing)
        cancelPendingCloseAction()
        open?.let(::cancelAutoClose)
    }

    /** Dashboard visibility, activity lifecycle, screensaver or blackout changed. */
    fun onVisibilityChanged() {
        val o = open ?: return
        if (!popUpVisible) {
            cancelAutoClose(o)
        } else if (o.ready && !o.settling && o.sheet.alive) {
            finishOpen(o)
        }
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
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) clearActionLoopState()
        touched = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
    }

    /** Any hardware or soft key press on the page resets action-loop tracking. */
    fun onUserKey() {
        clearActionLoopState()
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
        cancelPendingCloseAction()
        lifecycleGeneration++
        focusBefore = if (owner.isInTouchMode) null else owner.findFocus()
        put(view, slides = true) { made ->
            made.settling = true
            made.ready = true
            made.sheet.open {
                made.settling = false
                made.cards.finish()
                owner.recheckPopUpCameras()
                finishOpen(made)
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
        old.runCloseActionOnFinish = false
        owner.typedFields.across(old.sheet) {
            remove(old, keepIslands = true)
            put(view, slides = false, at, old) { made ->
                made.openActionFired = wasOpenFired
                made.closeActionFired = wasCloseFired
                made.settling = false
                made.ready = true
                made.sheet.scrollOffset = y
                // If rebuilt mid-slide before open_action/auto_close ran, finish opening now.
                finishOpen(made)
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
                onClosed = { onSheetClosed(made) },
                aside = { owner.sidebar.inset },
                look = look,
                canHostCameraOrWeb = canHostCameraOrWeb,
                slideLayerBudget = owner.viewCache.layerBudgets[view.index],
                onInteraction = { clearActionLoopState(); resetAutoClose(made) },
                onAttached = { if (open === made && made.ready && !made.settling) finishOpen(made) },
                onDetached = { cancelAutoClose(made) },
            )
            made = Open(view.index, view.path, previous?.dashboardKey ?: dashboardKeyOf(pageUrl), popUp.hash, sheet, cards, popUp, ctx, owner.resourcesList, icons, owner.dashboard)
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

    private fun finishOpen(o: Open) {
        if (open !== o || !o.sheet.alive || !popUpVisible) return
        armAutoClose(o)
        runOpenAction(o)
    }

    private fun onSheetClosed(o: Open) {
        val scheduleCloseAction = o.runCloseActionOnFinish && !o.closeActionFired
        o.runCloseActionOnFinish = false
        drop(o)
        if (!scheduleCloseAction || open != null) return
        val closeGen = ++lifecycleGeneration
        cancelPendingCloseAction()
        val run = Runnable {
            pendingCloseAction = null
            if (open == null && lifecycleGeneration == closeGen && popUpVisible) {
                runCloseAction(o)
            }
        }
        pendingCloseAction = run
        if (owner.isAttachedToWindow) owner.postOnAnimation(run) else o.ctx.main.post(run)
    }

    private fun armAutoClose(o: Open) {
        cancelAutoClose(o)
        if (o.autoCloseMs <= 0L || open !== o || !o.sheet.alive || !popUpVisible) return
        val run = Runnable {
            o.autoClose = null
            if (open !== o || !o.sheet.alive || !popUpVisible) return@Runnable
            if (busyForAutoClose(o)) {
                armAutoClose(o)
            } else {
                o.sheet.hideKeyboard()
                clearActionLoopState()
                close()
            }
        }
        o.autoClose = run
        o.ctx.main.postDelayed(run, o.autoCloseMs)
    }

    private fun resetAutoClose(o: Open) {
        if (o.autoClose != null && open === o && o.sheet.alive && popUpVisible) armAutoClose(o)
    }

    private fun cancelAutoClose(o: Open) {
        o.autoClose?.let(o.ctx.main::removeCallbacks)
        o.autoClose = null
    }

    private fun busyForAutoClose(o: Open): Boolean =
        touched || owner.openSheet != null || OpenWindows.hasModalDialog(owner) ||
            OpenWindows.holdsCards(owner) || isActivelyTyping(o)

    private fun isActivelyTyping(o: Open): Boolean {
        val field = o.sheet.findFocus() as? EditText ?: run {
            o.lastTypedField = null; o.lastTypedText = null; return false
        }
        val text = field.text?.toString().orEmpty()
        val composing = field.text?.let { BaseInputConnection.getComposingSpanStart(it) >= 0 } == true
        val same = o.lastTypedField?.get() === field
        val changed = (!same && text.isNotEmpty()) || (same && o.lastTypedText != text)
        o.lastTypedField = WeakReference(field)
        o.lastTypedText = text
        return composing || changed
    }

    private fun runOpenAction(o: Open) {
        if (o.openActionFired || !popUpVisible) return
        o.openActionFired = true
        val action = BubblePopUps.lifecycleAction(o.config.card.raw, "open_action") ?: return
        if (action.action == "navigate" || action.action == "url") {
            val now = SystemClock.uptimeMillis()
            expireActionLoopState(now)
            actionOpenTrail += o.hash
            actionOpensWithoutTouch++
            actionOpenAt = now
        }
        o.ctx.performAction(action, o.config.card.entity)
    }

    /** [leaving]: somebody is on the way to another page. One that leads elsewhere, or asks or shows something on top, isn't run over that. */
    private fun runCloseAction(o: Open, leaving: Boolean = false) {
        if (o.closeActionFired) return
        o.closeActionFired = true
        val action = BubblePopUps.lifecycleAction(o.config.card.raw, "close_action") ?: return
        if (leaving && (action.action in TAKES_THE_PAGE || o.ctx.asks(action.confirmation))) return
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
        val TAKES_THE_PAGE = setOf("navigate", "url", "more-info", "assist")

        /** After a view is shown: its first pictures, history and late states are in by then. */
        const val PREPARE_MS = 2_000L

        /** A page that hasn't scrolled for this long isn't scrolling: a fling moves it every frame. */
        const val REST_MS = 250L

        /** Cap chained `open_action` pop-up hops so circular configs cannot loop. */
        const val MAX_OPEN_CHAIN = 4

        /** Forget loop memory after 5 s: a real loop's next hop fires after the 300 ms slide plus slow-panel sheet build, while later untouched opens must work. */
        const val OPEN_CHAIN_WINDOW_MS = 5_000L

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
