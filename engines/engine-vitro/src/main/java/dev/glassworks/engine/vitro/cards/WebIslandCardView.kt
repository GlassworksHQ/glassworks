/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.cards.WebIslandPage.viewBackdrop
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.errorCardContent
import org.json.JSONObject
import kotlin.math.abs

/**
 * A card drawn in a browser page of its own (a web island, or the iframe card's frame): what VitroView does with its
 * page as views are built, shown and dropped ([WebIslandCardView] has the details).
 */
interface IslandCard {
    /** The card whose page this is: a card whose page keeps dying is given up for by its config (VitroView). */
    val islandConfig: CardConfig

    /** Whether its page is one of [pages]. */
    fun holds(pages: Set<Page>): Boolean

    /** Shows or hides its page ([Page.setActive]). Main thread. */
    fun setShown(shown: Boolean)

    /** Gives its page and slot up for the next build of the same card, or null when it has none. */
    fun handOff(): WebIslandCardView.Island?

    /** Closes its page ([Page.close]) and slot for good. Main thread; once. */
    fun release()
}

/**
 * What an island page reports when it can't make its card ([WebIslandCardView]'s `cardError`): HA's own message, as
 * its error card holds it ("Custom element doesn't exist: acme-card.", or what the card's `setConfig` threw).
 */
class IslandCardError(message: String) : IllegalStateException(message)

/**
 * Tier 3 Custom Card Escape Hatch ("GeckoView Micro-Web Island").
 *
 * Uses zero `android.webkit.WebView`: every Tier 3 island runs through Glassworks' wrapped
 * `Engine` (GeckoView) pointed at Vitro's loopback [VitroIslandServer], keeping CSS/JS rendering
 * 100% consistent across Android 6 (Mirror), Android 10 (S1 Plus), and Android 15+ while skipping
 * Home Assistant's 10+ MB frontend SPA.
 *
 * Communicates over a loopback WebSocket (`/__vitro/ws/<slotId>`) with a dependency-tracking
 * `hass.states` Proxy, `hass.callWS`, `hass.callService`, `hass.config`, and theme `:root` vars.
 */
class WebIslandCardView(
    ctx: VitroCardContext,
    config: CardConfig,
    private val fillViewport: Boolean = false,
    /** The card's slot in a sections view's grid, as HA's grid section gives it ([IslandGrid]); null outside one. */
    private val grid: IslandGrid? = null,
    /**
     * The island of an earlier build of this very card ([keyOf] equal), which [handOff] gave up: this card takes its
     * page and slot instead of opening a new page, and restyles it to its own theme. Null opens a new page.
     */
    adopted: Island? = null,
) : WebIslandBridge(ctx, config, adopted?.watchedEntities.orEmpty()), IslandCard, CssMinContent {

    override val islandConfig: CardConfig get() = config

    /**
     * An island's page and its slot on the island server, between a card that let it go ([handOff]) and the next
     * build of that card, which takes it. [close] ends it when no build does.
     */
    class Island internal constructor(
        val key: String,
        internal val page: Page,
        internal val slotId: String,
        /** The island's height when it was handed off (it reports a new one only when its content resizes). */
        internal val height: Int,
        private val server: VitroIslandServer,
        /** The page walked `hass.states` and asked for the registries: it asks once, so the next card keeps them up. */
        internal val walksAllStates: Boolean = false,
        internal val registriesAsked: Boolean = false,
        /** Whether the page was active when handed off: a paused one (a hidden view's) is shown again when needed. */
        internal val active: Boolean = true,
        /**
         * The island's address, and whether its document ever ran (its bridge connected). One that hadn't may have got
         * the parked slot's empty page meanwhile: the card that takes it loads [url] again.
         */
        internal val url: String = "",
        internal val loaded: Boolean = true,
        /**
         * The card's min-content width its page last reported, in CSS px (0: none): the page reports it again only
         * when it changes, so the next card starts from it ([CssMinContent]).
         */
        internal val minContentCss: Float = 0f,
        /**
         * How far the card's content ran past its end in the page, CSS px, as the page last reported it (0: none): the
         * page reports it again only when it changes, so the next card reaches as far ([overflowEndCss]).
         */
        internal val overflowEndCss: Float = 0f,
        /** How far the card ran past the bottom of its fixed grid slot, CSS px, as the page last reported it (0: none). */
        internal val overflowBottomCss: Float = 0f,
        /** The ids the page holds (its card's, and those it read: `watch`): the next card seeds and follows them from the start. */
        internal val watchedEntities: Set<String> = emptySet(),
    ) {
        fun close() {
            server.unregisterSlot(slotId)
            page.close()
        }
    }

    /**
     * The custom properties the cards around this one set in their card_mod, which reach it through HA's shadow roots
     * (a stack's `ha-card { --primary-text-color: … }`): the card scope it was built in, less the card's own card_mod
     * properties, which card-mod sets on the card's `ha-card` in the island as in HA.
     */
    private val inheritedVars: Map<String, String> = run {
        val own = ThemeResolver.parseCardMod(config.raw.optJSONObject("card_mod"), ctx.theme.vars).customProperties.keys
        if (own.isEmpty()) ctx.cardVars.toMap() else ctx.cardVars.filterKeys { it !in own }
    }

    /**
     * stack-in-card's style for the card it holds, when this island is one of its cards ([onMadeSeamless]): which of
     * the card's own `keep` options are on. Null for a card in no such container.
     */
    @Volatile private var stackKeep: JSONObject? = null
    private var slotId: String? = null

    /** The island's slot on the island server (the last part of its page's address); null without a page. */
    internal val islandSlotId: String? get() = slotId
    private var islandPage: Page? = null

    /** The island's address on the island server, and whether its document ever ran there (a bridge connected). */
    private var islandUrl = ""
    @Volatile private var documentRan = false

    /**
     * True once the island left this card for good ([release]) or for its next build ([handOff]). Main thread. From
     * then on, what the page says about its card (a line its old bridge read as the slot was handed over) is no longer
     * this card's: [report] drops it. The page says it again to the card that took it, on that card's own bridge.
     */
    private var islandGone = false

    override val pageLeft: Boolean get() = islandGone

    /**
     * Runs [block], what this card does with what the page said about its card, on the main thread, unless the island
     * left the card meanwhile ([islandGone]): a late `cardError` would fail a card that no longer shows the page, and
     * its grid answer is recorded by config ([IslandCardSizes.recordGrid]), so the card that took the page would take it.
     */
    private fun report(block: () -> Unit) {
        ctx.main.post { if (!islandGone) block() }
    }

    /** Whether the island's page is active ([setShown]); a new page starts active. */
    private var pageActive = true

    /**
     * Whether the page last said it is hidden (its document's `visibilityState`, the `visibility` message). Main
     * thread. A page that is hidden while this card shows it paints nothing ([showPageAgain]).
     */
    private var pageHidden = false

    /** How many times in a row [showPageAgain] asked a hidden page to show; a page that says it's visible resets it. */
    private var showRetries = 0

    /** Asks again while the page still says it is hidden ([showPageAgain]). */
    private val showCheck = Runnable { if (pageHidden) showPageAgain(ShowAsk.RETRY) }

    /** Why [showPageAgain] asks: the page's bridge connected, it said it's hidden, or it still is after an ask. */
    private enum class ShowAsk { CONNECTED, HIDDEN, RETRY }

    /**
     * Tells the island's page it is active again, when this card shows it ([pageActive]) and the card is on screen.
     *
     * Two writers set a GeckoView session active: [setShown], and GeckoView itself, which makes a session active when
     * its view gets a surface and inactive when the surface goes. An inactive page paints nothing, and GeckoView keeps
     * its last frame on screen (`preserveLayers`). A page opens inactive and the surface shows it while the page is
     * still loading; Gecko drops a `SetActive` that reaches a browser with no browsing context or no remote tab yet
     * (browser-custom-element's `docShellIsActive`, GeckoView 159), which a load's switch to a content process can
     * leave. Such an island showed its card's first frame for good, its icons missing while its page had them
     * (`x-sections-island-plain-light` at 498 px, device parity run 47380116517: every page's icons had their path).
     * So the page is asked again once its document runs ([ShowAsk.CONNECTED]), when the load is over, and when it says
     * it is hidden while shown ([ShowAsk.HIDDEN]), then again while it stays hidden ([ShowAsk.RETRY]): [MAX_SHOW_TRIES]
     * asks in all until it shows or this card is shown again, however often it says so. Asking an active page changes
     * nothing. A move between columns hides the page for a moment (its surface goes and comes back), so only a page
     * still hidden after an ask is a warning: the one that says the browser dropped a request. Main thread.
     */
    private fun showPageAgain(why: ShowAsk) {
        ctx.main.removeCallbacks(showCheck)
        if (islandGone || !pageActive || !isShown) return
        val page = islandPage ?: return
        if (why != ShowAsk.CONNECTED && showRetries >= MAX_SHOW_TRIES) return
        page.setActive(true)
        if (why == ShowAsk.CONNECTED) return
        if (why == ShowAsk.RETRY) {
            android.util.Log.w(TAG, "Island ${config.type}: its page stayed hidden on screen after it was asked to show; asked again")
        } else {
            android.util.Log.d(TAG, "Island ${config.type}: its page was hidden while on screen; asked to show again")
        }
        if (++showRetries < MAX_SHOW_TRIES) ctx.main.postDelayed(showCheck, SHOW_RETRY_MS)
    }

    /** A release queued by a detach, which an attach before it runs takes back (a layout that moves its cards). */
    private val releaseIfDetached = Runnable { if (!isAttachedToWindow) release() }

    /**
     * HA's error card, shown over the page while the card's script is late ([showWaitingError]); null otherwise. Main
     * thread.
     */
    private var waitingError: android.view.View? = null
    /** What the page said is missing while it waits, for the error it becomes if the script never comes. */
    private var waitingMessage = ""
    /** The wait for a late script ends: the card is HA's error card for good and its page closes. */
    private val giveUpWaiting = Runnable {
        if (waitingError == null || islandGone) return@Runnable
        waitingError = null
        fail("island", IslandCardError(waitingMessage))
    }
    /**
     * The card's slot in a sections grid as it is now ([IslandGrid]: its height in CSS px, what the page's `#mount` is
     * and the card's own `height: 100%` fills, and its row and column size). The slot follows what the card answers
     * to `getGridOptions()` ([onGridOptions]), and [setGridSlot] tells the page. Null outside a grid.
     */
    @Volatile private var gridNow: IslandGrid? = grid

    /**
     * Whether a container sizes a grid track by this card's min-content ([CssMinContent]: a layout-card grid's `1fr`
     * or `auto` column), so the page measures it ([minContentMessage]). Off elsewhere: the measure is a second layout
     * of the page on every resize and state update.
     */
    @Volatile private var minContentWanted = false

    /** The card's min-content width in its page, in CSS px (0 until the page reports it). Main thread. */
    private var minContentCss = 0f

    /**
     * How far the card's content runs past the card's end in its page, CSS px, as the page last reported it (0: none).
     * HA's `ha-card` has no `overflow: hidden`, so content wider than the card shows past its edge on HA's page:
     * clock-weather-card's forecast column at 150 px ends 17 CSS px past the card (#1296). A page can't paint outside
     * its viewport, so the island's page view reaches that far past the island ([applyOverflow]). Main thread.
     */
    private var overflowEndCss = 0f

    /**
     * How far the page's view reaches past the island's end now, device px: [overflowEndCss], no further than the
     * dashboard's edge, which HA's page shows nothing past either. 0: the view is the island's size, as before #1296.
     * Read by the bridge's thread ([onConnected][VitroIslandServer.SlotHandler.onConnected]).
     */
    @Volatile internal var overflowEndPx = 0
        private set

    /**
     * How much narrower than the island's whole device px its card's cell is on HA's page, CSS px, as the pages were
     * last told ([trimMessage]; 0: none). A sections grid's cell is whole app units, a fraction of a device px short
     * of the view's whole px ([HaGridLayout.LayoutParams.exactWidthCss]: 497.8 CSS px where the island is 747 device
     * px, 498). Read by the bridge's thread ([onConnected][VitroIslandServer.SlotHandler.onConnected]).
     */
    @Volatile internal var trimCss = 0f
        private set

    /**
     * Whether this card's page may hold a trim other than none: it was told one ([syncTrim], a connect), or it was
     * handed over from an earlier card ([adopted]), which may have told it its own cell's. Such a page hears the trim on
     * every connect, none included: [syncTrim] tells only a change, so a view rebuilt where the trim is 0 would never tell
     * the page that kept the earlier cell's 0.2. A new page starts at none and needs telling only of one.
     */
    @Volatile private var trimTold = adopted != null

    /**
     * How far the card's content runs past the bottom of its slot in its page, CSS px, as the page last reported it (0:
     * none). Only a slot of a fixed height can be run past (a sections grid's `grid_options.rows`): HA's grid gives the
     * card that height and doesn't clip it, so a card taller than its rows draws over the next row, which it doesn't
     * push (`x-census-apexcharts-card-day-power-annotated`: a 430 px chart, its header and its legend in a 504 px slot).
     * The island's page view reaches that far below the island ([applyOverflow]). Main thread.
     */
    private var overflowBottomCss = 0f

    /**
     * How far the page's view reaches below the island now, device px: [overflowBottomCss], no further than the bottom
     * of the view the island scrolls in ([roomBelow]). 0: the view is the island's height.
     */
    internal var overflowBottomPx = 0
        private set

    override fun minContentWidthPx(): Int =
        if (minContentCss > 0f) kotlin.math.ceil(minContentCss * ctx.dp).toInt() + paddingLeft + paddingRight else 0

    override fun wantMinContent() {
        if (minContentWanted) return
        minContentWanted = true
        synchronized(seedLock) { senders.forEach { it(minContentMessage()) } }
    }

    /**
     * What the card answered to `getGridOptions()` in its page (hui-card's `getElementGridOptions`), or HA's error
     * card's options once the card's `setConfig` refused its config; null until either. Main thread.
     */
    internal var gridOptions: JSONObject? = null
        private set

    /**
     * Hears each new [gridOptions] (main thread): the sections grid sizes the card's slot by it, as HA's grid section
     * asks hui-card on each render. Null outside a grid.
     */
    internal var onGridOptions: ((JSONObject) -> Unit)? = null
        set(value) {
            field = value
            gridOptions?.let { value?.invoke(it) }
        }

    /**
     * What the page paints under its card ([WebIslandPage.backdropUnder]): what lies under the island on the panel. Written on the main
     * thread, read by the bridge's.
     */
    @Volatile private var backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList())

    /** Where the island sat on the view's background when the page was last told ([sendPlace]). Main thread. */
    private var placeSent: String? = null

    /** Tells the page where the island sits on a view background it paints itself, on every frame it moved. */
    private val placeWatch = android.view.ViewTreeObserver.OnPreDrawListener { sendPlace(); spill.check(); true }

    /** The cards before this island that spill onto it, which its page paints under its card ([IslandSpill]). */
    internal val spill = IslandSpill(this)

    /** A layout pass ran: the cards that spill onto the island are measured again before the next frame ([IslandSpill]). */
    private val layoutWatch = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        spill.onLayout()
        // Where the dashboard's edge is from the island now: how far its page's view may reach past it (#1296).
        if (overflowEndCss > 0f || overflowBottomCss > 0f) applyOverflow()
        // The cell's exact width: the island may have moved to another one, or its grid to another width.
        syncTrim()
    }

    // An inline island sits in Vitro's vertical scroller: a vertical drag belongs to the scroller, while taps and
    // horizontal drags (sliders, carousels, charts) stay inside the island.
    private val touchSlop = ViewConfiguration.get(ctx.context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var gestureAxis = AXIS_NONE

    init {
        if (fillViewport) dropSurface()

        val server = ctx.islandServer
        val opener = ctx.openIslandPage
        if (server != null && opener != null) {
            lateinit var idRef: String
            val handler = object : VitroIslandServer.SlotHandler {
                override val html: String
                    get() = buildIslandHtml(
                        ctx, config, fillViewport, slotId = idRef, base = server.capPath, inherited = inheritedVars, grid = gridNow,
                        backdrop = backdrop,
                    )

                override fun onConnected(send: (JSONObject) -> Unit) {
                    // The snapshot goes first: no patch for this socket can be queued before it (the observer
                    // below takes the same lock). This card's theme before it: a page an earlier build of the card
                    // handed over was drawn in that build's.
                    documentRan = true
                    synchronized(seedLock) {
                        // How far the page's view reaches past the card, before the card is made: a page that loads
                        // again in a view still wider than the island keeps its card at the island's width. Only for an
                        // island whose card ran past it: any other page's card is the viewport's width already.
                        if (overflowEndPx > 0 || overflowEndCss > 0f) send(overflowMessage(overflowEndPx, ctx.dp, viewPxFor(overflowEndPx)))
                        // The theme as sent: one that changes before the socket is a sender below (the island attached
                        // onto a card's fill meanwhile, or into a stack) is sent to it again once it is (#1329).
                        val seededTheme = themeMessage().toString()
                        send(JSONObject(seededTheme))
                        // The cell's exact width, before the card is made (on the snapshot): the card's first layout is
                        // HA's width. None too, to a page that may hold another ([trimTold]).
                        if (trimCss > 0f || trimTold) {
                            trimTold = true
                            send(trimMessage(trimCss))
                        }
                        send(authMessage(currentToken(), currentUser()))
                        // The slot as it is now: a page handed over from a slot of another height, or one the card's
                        // grid answer resized while this socket was down, takes it before the card draws.
                        gridNow?.let { send(gridMessage(it)) }
                        if (minContentWanted) send(minContentMessage())
                        // The window as it is now: a page kept across a rotation, or a hand-over, was built for another.
                        currentViewport().let { send(viewportMessage(it.first, it.second)) }
                        // Where the connection is now: a page kept across a hand-over may still think it's down.
                        val up = ctx.haConnected()
                        sentConnected[send] = up
                        send(connMessage(up, ctx.haConnectionEpoch()))
                        // HA's config as the panel has it now: a page made before it arrived has none.
                        val config = ctx.haConfig().takeIf { it.length() > 0 }
                        if (config != null) send(configMessage(config)) else if (configWatch == null) seededWithoutConfig += send
                        seedInitialStates(send)
                        registries?.let { send(registriesMessage(it)) }
                        senders += send
                        // Where the island sits on a view background the page paints, read on the main thread: posted
                        // only now that this socket is one of the senders. Posted before, it could run while this
                        // thread was still seeding, reach only an older socket of the slot, and leave this page without
                        // it until the island moved.
                        ctx.main.post {
                            // Read on the main thread, which writes it: a change it made while this socket was still
                            // seeding reached only the senders before it (updateBackdrop), not this page.
                            themeMessage().takeIf { it.toString() != seededTheme && send in senders }?.let(send)
                            sendPlace(force = true)
                        }
                        // What earlier cards spill onto the island, drawn now for this page, under its card
                        // ([IslandSpill]): rendered on the main thread, sent to every page of the slot.
                        ctx.main.post { spill.pageConnected() }
                    }
                    // The document runs, so its load is over: the page is asked to show again if this card shows it
                    // ([showPageAgain]), in case the browser dropped the surface's request while it loaded.
                    ctx.main.post { showPageAgain(ShowAsk.CONNECTED) }
                }

                override fun onMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
                    handleIslandMessage(msg, send)
                }

                override fun onDisconnected(send: (JSONObject) -> Unit) {
                    // This socket's sender only: the others open for the slot keep getting patches. Its page's
                    // subscriptions end on HA's side too (the page asks for them again on its next socket).
                    val ended = synchronized(seedLock) {
                        senders -= send
                        sentConnected -= send
                        pageSubs.remove(send)?.values?.toList().orEmpty()
                    }
                    ended.forEach { it.cancel() }
                    synchronized(seedLock) { forgetSeed(send) }
                }
            }
            // The earlier build's page, if its slot is still there: the slot now answers to this card.
            val kept = adopted?.takeIf { server.replaceSlot(it.slotId, handler) }
            // What the page read while it waited for this card (its parked slot kept the ids): this card follows them.
            kept?.let { carryWatched(it.watchedEntities) }
            if (adopted != null && kept == null) adopted.close()
            val (id, url) = if (kept != null) kept.slotId to kept.url else server.registerSlot(handler)
            idRef = id
            slotId = id
            islandUrl = url
            // A page whose document ran keeps it; one handed over before that loads the island now (it may hold the
            // parked slot's empty page).
            if (kept != null) documentRan = kept.loaded

            val page = kept?.page ?: opener(url)
            if (page != null) {
                islandPage = page
                val h = if (fillViewport) LayoutParams.MATCH_PARENT
                    else kept?.height ?: grid?.heightCss?.let { ctx.px(it) } ?: ctx.px(160f)
                addView(page.view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, h))
                if (kept == null || (!kept.loaded && url.isNotEmpty())) page.load(url)
                if (kept != null) {
                    // Paused under the card before this one: setShown(true) shows it again.
                    pageActive = kept.active
                    // What the page measured for the card before this one: it reports again only on a change.
                    minContentCss = kept.minContentCss
                    // Its overflow too: the page keeps its card the view's width less it ([applyOverflow]).
                    overflowEndCss = kept.overflowEndCss
                    overflowBottomCss = kept.overflowBottomCss
                    applyOverflow()
                    // The page asked for these once, from the card before this one.
                    if (kept.walksAllStates) walksAllStates = true
                }
                // The page walks `hass.states` (handed over, or a page of this card did before): its view follows every entity.
                if (walksAllStates) ctx.watchAllEntities()
                if (kept?.registriesAsked == true) askRegistries()

                // `send` only queues (the island server writes on the socket's own thread): this runs on HA's event
                // thread under the store's write lock, where a write to a browser that stopped reading would block.
                // Renewed on attach: a layout that moves the card detaches and attaches it, and the island stays.
                renewing {
                    ctx.store.subscribeAny { changed ->
                        synchronized(seedLock) {
                            if (senders.isEmpty()) return@subscribeAny
                            // A token that changed and wasn't sent yet goes before the patch (belt and braces: the
                            // token watcher below sends it as it arrives).
                            sendTokenIfChanged()
                            patchFor(changed)?.let { patch -> senders.forEach { it(patch) } }
                        }
                    }
                }
                // HA's display data (entity registry, icon translations) landed: send only changed icons (#1719).
                renewing(::subscribeDisplayIcons)
                // A new token (a reconnect refreshed it) goes to the page as it arrives, with no state change needed: a
                // reconnect that changed no state sends no patch.
                renewing { ctx.watchToken { synchronized(seedLock) { sendTokenIfChanged() } } }
                // HA's answer for more entities landed: a page seeded before it gets the whole store, complete.
                renewing {
                    val off = ctx.store.subscribeSnapshot { synchronized(seedLock) { completeSeeds() } }
                    // A snapshot listener hears only later answers: one that landed before it (a bridge seeded while
                    // the card was still being built, or while it was detached) is checked for here.
                    synchronized(seedLock) { completeSeeds() }
                    off
                }
                // The connection to HA went down or is back: the page's `hass.connection` hears of it, and its
                // subscriptions start again on the new connection (HA dropped them with the old one). On while the
                // card is detached too (a move in the layout): a drop then is never missed, and live ones stay live.
                connectionWatch = ctx.watchConnection { up -> synchronized(seedLock) { connectionChanged(up) } }
                // A change between the bridge's seed and the watcher above went unheard: where it is now. Idempotent:
                // live subscriptions stay, waiting ones start, and a bridge told this already hears nothing.
                synchronized(seedLock) { connectionChanged(ctx.haConnected()) }
                configWatch = ctx.watchConfig { config ->
                    synchronized(seedLock) {
                        val msg = configMessage(config)
                        senders.forEach { it(msg) }
                        configSent = true
                    }
                }
                // HA's config that arrived between a bridge's seed (which had none) and the watcher above went unheard:
                // it goes now. A page told it already gets nothing more.
                synchronized(seedLock) {
                    if (!configSent) ctx.haConfig().takeIf { it.length() > 0 }?.let { config ->
                        val msg = configMessage(config)
                        senders.filter { it in seededWithoutConfig }.forEach { it(msg) }
                    }
                    seededWithoutConfig.clear()
                }
            } else {
                server.unregisterSlot(id)
                slotId = null
                showPlaceholder()
            }
        } else {
            showPlaceholder()
        }
    }

    private fun showPlaceholder() {
        val note = TextView(ctx.context).apply {
            text = "Custom card island: ${config.type}"
            setTextColor(ctx.theme.secondaryTextColor)
            setPadding(ctx.px(14f), ctx.px(14f), ctx.px(14f), ctx.px(14f))
        }
        addView(note, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }


    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!fillViewport) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    gestureAxis = AXIS_NONE
                }
                MotionEvent.ACTION_MOVE -> if (gestureAxis == AXIS_NONE) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        gestureAxis = if (dx > dy) AXIS_HORIZONTAL else AXIS_VERTICAL
                        // Horizontal: keep the scroller out. Vertical: let it take the gesture over.
                        super.requestDisallowInterceptTouchEvent(gestureAxis == AXIS_HORIZONTAL)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gestureAxis = AXIS_NONE
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** The island's engine view may ask to keep every gesture; a vertical drag of an inline island is not its to keep. */
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (!fillViewport && disallowIntercept && gestureAxis == AXIS_VERTICAL) return
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun handlePageMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
        when (msg.optString("type")) {
            // The page couldn't make the card (HA's createCardElement would show its error card): this card is HA's
            // error card from now on, natively.
            "cardError" -> {
                val message = msg.optString("message").take(MAX_ERROR_CHARS).ifBlank { "Configuration error" }
                // A script that hasn't defined the card yet may still: HA's error card shows meanwhile, and the page
                // stays for it. Anything else (a setConfig that threw) is that error card for good.
                // HA's error card stands in its place, at the error card's size in a sections grid: one task, so nothing
                // runs between the two. A waiting one's size isn't the card's: it isn't recorded for its config.
                val waiting = msg.optBoolean("waiting", false)
                report {
                    if (waiting) showWaitingError(message) else fail("island", IslandCardError(message))
                    gridAnswered(HaGridSize.errorCardOptions(), persist = !waiting)
                }
            }
            // hui-card's getElementGridOptions, which HA's grid section sizes the card's slot by: as the card answered.
            "gridOptions" -> {
                val options = gridOptionsOf(msg.optJSONObject("options")) ?: return
                report { if (failure == null && waitingError == null) gridAnswered(options) }
            }
            // The late script arrived: the page makes the card, which takes the error card's place.
            "cardDefined" -> report { scriptArrived() }
            // The page's document went hidden or visible (island-bridge.js, vitroReportVisibility). Hidden while this
            // card shows it, it paints nothing and its island keeps its last frame: it's asked to show again.
            "visibility" -> {
                val hidden = msg.optBoolean("hidden", false)
                report {
                    pageHidden = hidden
                    if (!hidden) {
                        showRetries = 0
                        ctx.main.removeCallbacks(showCheck)
                    } else {
                        showPageAgain(ShowAsk.HIDDEN)
                    }
                }
            }
            "resize" -> {
                // The page holds its card at the width it has until it hears how far its view reaches ([overflowMessage]):
                // every pin is answered, by a full-screen island too (its view reaches nowhere past the card), or the
                // page's card would keep a pixel width for good.
                val pinned = msg.optBoolean("overflowPinned", false)
                if (fillViewport) {
                    if (pinned) send(overflowMessage(0, ctx.dp))
                    return
                }
                val pxH = islandHeightPx(msg.optDouble("height", 160.0).takeIf { it.isFinite() } ?: 160.0)
                // The card's min-content width, when a container asked for it ([wantMinContent]).
                val minW = msg.optDouble("minWidth", Double.NaN).takeIf { it.isFinite() && it >= 0 }?.toFloat()
                // How far the card's content runs past its end (#1296); a page that doesn't say has none.
                val end = msg.optDouble("overflowEnd", 0.0).takeIf { it.isFinite() && it > 0 }?.coerceAtMost(MAX_OVERFLOW_CSS)?.toFloat() ?: 0f
                // How far it runs past the bottom of a fixed grid slot; a page that doesn't say has none.
                val bottom = msg.optDouble("overflowBottom", 0.0).takeIf { it.isFinite() && it > 0 }?.coerceAtMost(MAX_OVERFLOW_CSS)?.toFloat() ?: 0f
                ctx.main.post {
                    // The island left this card (or the card failed): its pin is answered with the reach this card has,
                    // and nothing else changes. A card headed for HA's error card takes no new size.
                    if (islandGone || failure != null) {
                        if (pinned) send(overflowMessage(overflowEndPx, ctx.dp, viewPxFor(overflowEndPx)))
                        return@post
                    }
                    // Only a fixed slot can be run past: a report from one whose rows turned `auto` since the page
                    // measured (its grid message still on the way) would grow an auto row's island by that much.
                    val bottom = if (gridNow?.heightCss != null) bottom else 0f
                    if (minW != null && minW != minContentCss) {
                        minContentCss = minW
                        requestLayout()
                    }
                    val v = islandPage?.view
                    if (v == null) {
                        // No view to reach past the card with (a page shown nowhere, or let go): kept for when there is
                        // one ([layoutWatch]), and a pin answered with the reach the page has now.
                        overflowEndCss = end
                        overflowBottomCss = bottom
                        if (pinned) send(overflowMessage(overflowEndPx, ctx.dp))
                        return@post
                    }
                    if (pageHeight(v) != pxH) {
                        // The new height only: the view keeps reaching past the card as far as it did.
                        v.layoutParams = pageParams(pxH, overflowEndPx, overflowBottomPx)
                    }
                    if (end != overflowEndCss || pinned || bottom != overflowBottomCss) {
                        // Answered even when the view stays as it is (the dashboard's edge, or a page that loaded again
                        // and measured what this card already had): the page lets its card follow the view again. A
                        // change below only isn't: the page's card keeps its slot's height whatever the view's.
                        val answer = end != overflowEndCss || pinned
                        overflowEndCss = end
                        overflowBottomCss = bottom
                        applyOverflow(answer = answer)
                    }
                }
            }
            // Where the page's own card is opaque ([IslandSpill.setCover]): the spill shows only round it, and at its
            // rounded corners. No box: the card lets the spill through, or the page can't tell.
            "cover" -> {
                val box = coverOf(msg)
                report {
                    val changed = if (box == null) spill.setCover(0f, 0f, 0f, 0f, null, ctx.dp)
                    else spill.setCover(box[0], box[1], box[2], box[3], box.copyOfRange(4, 8), ctx.dp)
                    // What the spill draws changed with it: rendered again now, not on the island's next frame. The same
                    // cover said again (every new bridge says it) changes nothing.
                    if (changed) spill.check()
                }
            }
            "cardSize" -> {
                // The card's getCardSize, which HA's masonry view weighs it by ([IslandCardSizes]).
                val size = msg.optDouble("size", 1.0).takeIf { it.isFinite() && it >= 0 } ?: 1.0
                report { ctx.islandCardSize(config, size) }
            }
        }
    }

    /** Whether the island's page is one of [pages]. */
    override fun holds(pages: Set<Page>): Boolean = islandPage?.let { it in pages } == true

    /**
     * Shows or hides the island's page ([Page.setActive]): a page on a view that isn't on screen stops painting.
     * Main thread.
     */
    override fun setShown(shown: Boolean) {
        if (shown == pageActive) return
        // Hidden on purpose: no asking it to show again. Shown: a page that says it's still hidden is asked from here on.
        ctx.main.removeCallbacks(showCheck)
        showRetries = 0
        pageActive = shown
        islandPage?.setActive(shown)
    }

    /**
     * Gives the island up for the next build of this card (the view is being built again), or null when it has none.
     * The page leaves this card; its slot stays until that build takes it ([Island]) or [Island.close] ends it. Until
     * then the slot answers to no card ([PARKED]): what the page sends meanwhile reaches nothing, and what it says about
     * its card once (its error, its script arriving, its size) it says again on its next bridge, to the card that took
     * it (island-bridge.js `vitroReannounce`).
     */
    override fun handOff(): Island? {
        if (islandGone) return null
        // A card that failed (its error card's tile may still be on its way, [fail]) gives its page to no build: the
        // failure may be one from this side (the card threw as it drew or updated), which the page knows nothing of
        // and wouldn't say to the next card. It closes, and the next build opens its own page, which reports its own
        // error if it has one.
        if (failure != null) {
            release()
            return null
        }
        // A page still waiting for its card's script already told this card so, and won't tell the next build: it
        // closes, and the next build's page waits on its own (its own error card, its own time limit).
        if (waitingError != null) {
            release()
            return null
        }
        val page = islandPage ?: return null
        val id = slotId ?: return null
        val server = ctx.islandServer ?: return null
        islandGone = true
        detached = true
        ctx.main.removeCallbacks(showCheck)
        releaseRegistries()
        endPageSubs()
        // The ids the page reads while it waits for the next build: that build follows them with the ones it read here.
        val watched: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        server.replaceSlot(id, parkedFor(PARKED, watched))
        // After the swap: a watch this card's bridge still handled is in, and a later one reaches the parked slot.
        watched.addAll(watchedNow())
        val height = pageHeight(page.view)
        removeView(page.view)
        clearSenders()
        islandPage = null
        slotId = null
        // What the page asked for once, and won't ask again: the next card keeps it up.
        return Island(
            keyOf(config, fillViewport, ctx.viewType, grid), page, id, height, server, walksAllStates, registriesAsked.get(), pageActive,
            islandUrl, documentRan, minContentCss, overflowEndCss, overflowBottomCss, watched,
        )
    }

    /** Closes the island for good: its slot goes and its page ([Page.close]) stops. Main thread; once. */
    override fun release() {
        ctx.main.removeCallbacks(releaseIfDetached)
        ctx.main.removeCallbacks(giveUpWaiting)
        ctx.main.removeCallbacks(showCheck)
        if (islandGone) return
        islandGone = true
        detached = true
        releaseRegistries()
        endPageSubs()
        clearSenders()
        slotId?.let { ctx.islandServer?.unregisterSlot(it) }
        slotId = null
        islandPage?.close()
        islandPage = null
    }

    /**
     * The card failed and is HA's error card now: its page closes at once, with its slot and bridges, rather than
     * when the card leaves the view.
     */
    override fun onCardFailed() = release()

    /**
     * The card's script didn't define it in time ([message]: HA's "Custom element doesn't exist"): HA's error card in
     * its place, as HA's createCardElement shows one, while the page keeps waiting. A script that comes within
     * [SCRIPT_WAIT_MS] gives the card back ([scriptArrived]); after that the card is that error card for good and its
     * page closes, so a card whose script never comes (a typo, a resource that failed to load) holds no browser page.
     * Main thread.
     */
    internal fun showWaitingError(message: String) {
        if (failure != null || islandGone || waitingError != null) return
        android.util.Log.i(TAG, "Island ${config.type}: its script hasn't defined it yet; waiting up to ${SCRIPT_WAIT_MS / 1000} s")
        waitingMessage = message
        val error = errorCardContent(ctx)
        waitingError = error
        // The page draws nothing yet: the card's height is the error card's.
        if (!fillViewport) islandPage?.view?.let { it.layoutParams = pageParams(1, overflowEndPx, overflowBottomPx) }
        addView(error, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ctx.main.postDelayed(giveUpWaiting, SCRIPT_WAIT_MS)
    }

    /** The late script defined the card: the error card goes, and the page's card takes its place. Main thread. */
    internal fun scriptArrived() {
        val error = waitingError ?: return
        ctx.main.removeCallbacks(giveUpWaiting)
        waitingError = null
        // Until the card reports its size, the page holds the error card's: no jump in the column.
        val h = error.height.takeIf { it > 0 }
        removeView(error)
        if (!fillViewport && h != null) islandPage?.view?.let { it.layoutParams = pageParams(h, overflowEndPx, overflowBottomPx) }
    }

    /** Records the card's grid answer [options] ([gridOptions]) and passes it on, when it changed. Main thread. */
    private fun gridAnswered(options: JSONObject, persist: Boolean = true) {
        if (grid == null || gridOptions?.toString() == options.toString()) return
        gridOptions = options
        // [persist] false: a size that isn't the card's own (HA's error card while its script may still come).
        if (persist) IslandCardSizes.recordGrid(config.raw, options)
        onGridOptions?.invoke(options)
    }

    /**
     * The card's slot in the grid is now [slot] (its height in CSS px, null: as tall as the card; its row and column
     * size): the page's `#mount` takes it, which the card fills, and the page reports the card's new height. Main thread.
     */
    internal fun setGridSlot(slot: IslandGrid) {
        if (grid == null || slot == gridNow) return
        gridNow = slot
        synchronized(seedLock) { senders.forEach { it(gridMessage(slot)) } }
        // A slot as tall as its card can't be run past: the reach below ends now, not at the page's next report.
        if (slot.heightCss == null && overflowBottomCss > 0f) {
            overflowBottomCss = 0f
            applyOverflow()
        }
    }

    /** The dashboard's window in CSS px as the pages were last told it (the page's own copy is baked in at its start). */
    private var viewportSent = currentViewport()

    private fun currentViewport(): Pair<Float, Float> {
        val dm = ctx.context.resources.displayMetrics
        return dm.widthPixels / ctx.dp to dm.heightPixels / ctx.dp
    }

    /**
     * Tells every page of this card the window's new size when it changed since they were told: an island's media
     * queries answer for the dashboard's window, which a rotation or a multi-window resize moves (the generic app).
     * The page rewrites its rules for it and fires `change` on the `matchMedia` lists the size flips. Main thread.
     */
    private fun syncViewport() {
        val now = currentViewport()
        if (now == viewportSent) return
        viewportSent = now
        val msg = viewportMessage(now.first, now.second)
        synchronized(seedLock) { senders.forEach { it(msg) } }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        syncViewport()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        syncViewport()
    }

    /** Whether HA's error card stands in for the card while its script is late ([showWaitingError]). */
    internal val waitingForScript: Boolean get() = waitingError != null

    override fun onAttachedToWindow() {
        val wasDetached = attachedOnce
        attachedOnce = true
        // When returning from a detach, `seedInitialStates` below resynchronizes states and icons together in one
        // `snapshot`; suppress icon-only catch-up here so a state-dependent icon never lands ahead of its state.
        resyncingAttach = wasDetached && !islandGone
        try { super.onAttachedToWindow() } finally { resyncingAttach = false }
        ctx.main.removeCallbacks(releaseIfDetached)
        // Where it sits decides what the page paints under its card (a stack-in-card's fill, or the view's).
        updateBackdrop()
        if (!fillViewport) {
            viewTreeObserver.addOnPreDrawListener(placeWatch)
            viewTreeObserver.addOnGlobalLayoutListener(layoutWatch)
        }
        // Into a card that already has a layer (a child made later in a card of fixed size): off it, or it's blank.
        dev.glassworks.engine.vitro.ui.LayerPool.liftLayersAbove(this)
        // Back from a move (the observer was off while detached): the page catches up on what changed meanwhile.
        // The token watcher was off too: a token that arrived meanwhile goes first, then the states.
        if (wasDetached && !islandGone) synchronized(seedLock) {
            sendTokenIfChanged()
            senders.forEach { seedInitialStates(it) }
            noteDisplaySynced()
        }
    }

    /** True once the card was first attached: a later attach is a return. */
    private var attachedOnce = false

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(placeWatch)
        viewTreeObserver.removeOnGlobalLayoutListener(layoutWatch)
        spill.onDetached()
        placeSent = null
        super.onDetachedFromWindow()
        // A card that left the tree is gone, unless it comes back before the next turn of the main loop (a layout
        // that moves its cards between columns detaches and attaches them at once): then it keeps its island.
        if (!islandGone) ctx.main.post(releaseIfDetached)
    }

    /**
     * The page draws the card's whole `ha-card`, its border included, so it fills this card from its outer edge, as
     * the card's `ha-card` fills its slot in HA. Laid out inside the frame's border, the page sat one border in, with
     * the frame's border drawn round its own: a second outline, and the card that much taller.
     */
    override val contentInsideBorder: Boolean get() = false

    /**
     * Whether the island's page is to be given what earlier cards spill onto it ([IslandSpill]): an inline island whose
     * page is connected. A view-sized island is the view, and nothing lies under it. Main thread.
     */
    internal fun spillWanted(): Boolean = !fillViewport && islandPage != null && senders.isNotEmpty()

    /**
     * Gives the page what earlier cards spill onto the island, [line] as [spillLine] made it (null: none), to paint under
     * its card. Each bridge keeps only the newest spill it hasn't written yet ([VitroIslandServer.Line.coalesce]). Main
     * thread ([IslandSpill]).
     */
    internal fun sendSpill(line: VitroIslandServer.Line?) {
        val msg = line ?: NO_SPILL
        senders.forEach { it(msg) }
    }

    /** CSS px to device px on this panel ([IslandSpill] reads it to place the spill). */
    internal val pageDp: Float get() = ctx.dp

    /**
     * The page view's layout in the island: [heightPx] tall and [bottomPx] more below it, the island's width and [endPx]
     * more past its end. A negative end margin, so the view follows the island's width as it lays out, with nothing to
     * tell the page. The island keeps its own height (its grid slot measures it exactly) and lays the taller view out
     * from its top, so the view runs past its bottom over whatever lies below, which it doesn't push.
     */
    private fun pageParams(heightPx: Int, endPx: Int, bottomPx: Int = 0) =
        FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, if (heightPx > 0 && bottomPx > 0) heightPx + bottomPx else heightPx).apply {
            if (endPx > 0) rightMargin = -endPx
        }

    /** The page view's height less what it reaches below the island ([overflowBottomPx]): the island's height. */
    private fun pageHeight(v: android.view.View): Int {
        val h = v.layoutParams?.height ?: return ctx.px(160f)
        return if (h > 0 && overflowBottomPx > 0) h - overflowBottomPx else h
    }

    /**
     * How far below the island the view it scrolls in reaches, device px: as far as the page's view may go
     * ([overflowBottomPx]). In a scrolling view that is the bottom of what it scrolls, not of the screen, so the reach
     * doesn't change as it scrolls; elsewhere the dashboard's own bottom. 0 before the island is laid out in a window.
     */
    private fun roomBelow(): Int {
        if (!isAttachedToWindow || height <= 0) return 0
        val ancestors = generateSequence(parent) { it.parent }
        val scroller = ancestors.firstOrNull { it is android.widget.ScrollView || it is dev.glassworks.engine.vitro.ui.VitroView }
        val bound = (scroller as? android.widget.ScrollView)?.takeIf { it.childCount > 0 }?.getChildAt(0)
            ?: scroller as? android.view.View ?: rootView ?: return 0
        val mine = IntArray(2)
        val its = IntArray(2)
        getLocationInWindow(mine)
        bound.getLocationInWindow(its)
        return (its[1] + bound.height - (mine[1] + height)).coerceAtLeast(0)
    }

    /**
     * How far past the island's end the dashboard reaches, device px: as far as the page's view may go
     * ([overflowEndPx]), since HA's page shows nothing past the screen. 0 before the island is laid out in a window.
     */
    private fun roomPastEnd(): Int {
        if (!isAttachedToWindow || width <= 0) return 0
        val root = generateSequence(parent) { it.parent }.firstOrNull { it is dev.glassworks.engine.vitro.ui.VitroView } as? android.view.View
            ?: rootView ?: return 0
        val mine = IntArray(2)
        val its = IntArray(2)
        getLocationInWindow(mine)
        root.getLocationInWindow(its)
        return (its[0] + root.width - (mine[0] + width)).coerceAtLeast(0)
    }

    /**
     * Lets the page's view reach [overflowEndCss] past the island's end, no further than the dashboard's edge
     * ([roomPastEnd]), and no further at all when it has none: the view, and its browser's surface, is only as big as
     * what the page shows (#1296). While it reaches past, the island doesn't clip its children and holds no hardware
     * layer ([spillContent]), as a native card whose content spills. The page hears of a change ([overflowMessage]), and
     * of an unchanged one when [answer]. Below the island likewise, [overflowBottomCss] no further than the bottom of the
     * view it scrolls in ([roomBelow]); the page isn't told that reach, since its card keeps its slot's height in px.
     * Main thread: as the page reports, and on every layout (the island moved).
     */
    private fun applyOverflow(answer: Boolean = false) {
        if (fillViewport) return
        val v = islandPage?.view ?: return
        val want = if (overflowEndCss > 0f) minOf(kotlin.math.ceil(overflowEndCss * ctx.dp - 0.01f).toInt(), roomPastEnd()) else 0
        val below = if (overflowBottomCss > 0f) minOf(kotlin.math.ceil(overflowBottomCss * ctx.dp - 0.01f).toInt(), roomBelow()) else 0
        val endChanged = want != overflowEndPx
        if (endChanged || below != overflowBottomPx) {
            val base = pageHeight(v)
            overflowEndPx = want
            overflowBottomPx = below
            v.layoutParams = pageParams(base, want, below)
            if (want > 0 || below > 0) spillContent(v) else unspillContent(v)
        }
        // The page hears only of the reach past its end: its card's height is its slot's, whatever the view's.
        if (!endChanged && !answer) return
        val msg = overflowMessage(want, ctx.dp, viewPxFor(want))
        synchronized(seedLock) { senders.forEach { it(msg) } }
    }

    /**
     * The width of the page's view when it reaches [endPx] past the island, device px ([pageParams]: the island's inside,
     * and that much past its end), or 0 before the island is laid out. An estimate from this view's last layout, as the
     * new one hasn't run yet: the page compares it within a CSS px, and applies the answer after a second whatever it
     * sees. Read on the bridge's thread too.
     */
    private fun viewPxFor(endPx: Int): Int = width.let { w -> if (w > 0) w - paddingLeft - paddingRight + endPx else 0 }

    /**
     * How much narrower than the island its card's cell is on HA's page, CSS px: the cell's exact width
     * ([HaGridLayout.LayoutParams.exactWidthCss], of the grid child the island fills, less what that child pads around
     * it) short of the island's whole device px, when that's less than one device px. 0 outside a sections grid, for a
     * full-viewport island, for an island beside other cards in its cell (a horizontal stack's: its share of the
     * fraction isn't its own to take), or when the cell and the island differ by more (another layout, not the cell's
     * rounding). apexcharts-card sizes its chart from its box's `clientWidth`, a whole CSS px: in a 497.8 px cell the
     * chart's box is 496.47 px on HA's page, `clientWidth` 496, and was 496.67 in a 498 px island, 497, so the donut was
     * a px wider and 1.6 device px taller (device parity run, `w498/x-census-apexcharts-card-donut-title`).
     */
    internal fun exactTrimCss(): Float {
        if (fillViewport || width <= 0) return 0f
        val dp = ctx.dp
        var v: android.view.View = this
        while (true) {
            val lp = v.layoutParams
            if (lp is dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams) {
                if (lp.exactWidthCss.isNaN()) return 0f
                val exact = lp.exactWidthCss - (v.width - width) / dp
                val trim = width / dp - exact
                return if (trim * dp > 0.001f && trim * dp < 1f) Math.round(trim * 1000.0).toFloat() / 1000f else 0f
            }
            val p = v.parent as? android.view.ViewGroup ?: return 0f
            // Only padding and margins around it on the way up, never a card beside it.
            val m = v.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            if (p.width != v.width + p.paddingLeft + p.paddingRight + (m?.leftMargin ?: 0) + (m?.rightMargin ?: 0)) return 0f
            v = p
        }
    }

    /** Tells the pages the card's [exactTrimCss] when it changed since they were told. Main thread, after a layout. */
    private fun syncTrim() {
        val now = exactTrimCss()
        if (now == trimCss) return
        trimCss = now
        if (now > 0f) trimTold = true
        val msg = trimMessage(now)
        synchronized(seedLock) { senders.forEach { it(msg) } }
    }

    /**
     * Tells the page where the island sits on the view's background, when the page paints that background itself (it
     * isn't one color): its offset from the view's top left corner and the view's size, in CSS px. Only when it moved,
     * unless [force]. Main thread.
     */
    private fun sendPlace(force: Boolean = false) {
        if (fillViewport || backdrop.color != null || senders.isEmpty() || !isAttachedToWindow) return
        val root = generateSequence(parent) { it.parent }.firstOrNull { it is dev.glassworks.engine.vitro.ui.VitroView } as? android.view.View
            ?: rootView ?: return
        val mine = IntArray(2)
        val its = IntArray(2)
        getLocationInWindow(mine)
        root.getLocationInWindow(its)
        val msg = placeMessage(mine[0] - its[0], mine[1] - its[1], root.width, root.height, ctx.dp)
        val key = msg.toString()
        if (!force && key == placeSent) return
        placeSent = key
        senders.forEach { it(msg) }
    }

    /** Takes the island's backdrop where it sits now, and restyles a connected page when it changed. Main thread. */
    private fun updateBackdrop() {
        if (fillViewport) return
        val now = WebIslandPage.backdropUnder(this, ctx)
        if (now == backdrop) return
        backdrop = now
        if (senders.isNotEmpty()) {
            val msg = themeMessage()
            senders.forEach { it(msg) }
            sendPlace(force = true)
        }
    }

    /**
     * The bridge message that restyles the island to this card's theme, and to stack-in-card's style on its cards when
     * it is one of them (`stack`, null otherwise).
     */
    private fun themeMessage(): JSONObject = JSONObject()
        .put("type", "theme")
        .put("css", themeCss(ctx, fillViewport, inheritedVars, backdrop))
        .put("dark", ctx.theme.dark)
        .put("name", ctx.theme.name)
        .put("stack", stackKeep ?: JSONObject.NULL)

    // vertical-stack-in-card 1.1.4 (vertical-stack-in-card.js:229-278): box-shadow and border off, the fill and the
    // corners kept, but `border-radius: 0` on a card whose `ha-card` isn't in a shadow root (island-bridge.js).
    override fun onMadeBorderless() = onMadeSeamless(keepBackground = true, keepRadius = true, keepBoxShadow = false, keepMargin = false, vsic = true)

    override fun onMadeSeamless(keepBackground: Boolean, keepRadius: Boolean, keepBoxShadow: Boolean, keepMargin: Boolean) =
        onMadeSeamless(keepBackground, keepRadius, keepBoxShadow, keepMargin, vsic = false)

    private fun onMadeSeamless(keepBackground: Boolean, keepRadius: Boolean, keepBoxShadow: Boolean, keepMargin: Boolean, vsic: Boolean) {
        stackKeep = JSONObject().put("background", keepBackground).put("border_radius", keepRadius)
            .put("box_shadow", keepBoxShadow).put("margin", keepMargin).apply { if (vsic) put("vsic", true) }
        // The stack builds its cards before it holds them, and before the island is attached, which is where the
        // backdrop is read ([updateBackdrop]): until then it is the stack's own card fill, the theme's, so the page's
        // first paint (its HTML) already shows that, not the view's color. The stack's card_mod is read on attach.
        if (!fillViewport && !isAttachedToWindow) backdrop = backdropOf(ctx, listOf(ctx.theme.cardBackgroundColor))
        // A page already connected (one handed over from an earlier build) is told now; a new one hears it on connect.
        if (senders.isNotEmpty()) {
            val msg = themeMessage()
            senders.forEach { it(msg) }
        }
    }

    /**
     * The island's height in pixels for a card [cssHeight] CSS px tall. A card that draws nothing (0) collapses to
     * one pixel, where HA gives it no height: its page stays on screen, so it reports again when it draws (a page
     * with no surface might not). A long card (a calendar, a table) grows to [MAX_SCREENS] screens, at least
     * [MIN_CAP_CSS] CSS px: the island is one browser surface, and its memory grows with its height.
     */
    internal fun islandHeightPx(cssHeight: Double): Int {
        if (cssHeight <= 0) return 1
        val screenCss = context.resources.displayMetrics.heightPixels / ctx.dp
        val cap = maxOf(MIN_CAP_CSS.toFloat(), screenCss * MAX_SCREENS).toInt()
        // To the nearest device pixel, as the browser places the next card under it: the page reports a fraction of a
        // CSS px (a 171.33 px card at density 1.5 is 257 px, not the 258 of 172).
        return maxOf(1, Math.round(cssHeight.coerceAtMost(cap.toDouble()) * ctx.dp).toInt())
    }

    internal fun islandHeightPx(cssHeight: Int): Int = islandHeightPx(cssHeight.toDouble())

    companion object {
        /**
         * How long an island page waits for a card's late script once HA's error card shows ([showWaitingError]): a
         * cold cache on a slow panel takes seconds, not minutes.
         */
        internal const val SCRIPT_WAIT_MS = 120_000L

        /** How long [showPageAgain] waits for a hidden page it asked to show before it asks again, and how often in a row. */
        internal const val SHOW_RETRY_MS = 500L
        internal const val MAX_SHOW_TRIES = 5

        private const val TAG = "VitroIsland"

        /** An island grows to this many screens at most ([islandHeightPx]). */
        internal const val MAX_SCREENS = 3

        /** The least an island may grow to, in CSS px, on a short screen ([islandHeightPx]). */
        internal const val MIN_CAP_CSS = 1200

        /**
         * The most a page's card may run past its end that the island shows, CSS px: a bound on a page's word, a
         * screen's width. The dashboard's edge ([roomPastEnd]) bounds it on a panel long before.
         */
        internal const val MAX_OVERFLOW_CSS = 2048.0

        /** The most of an island's error message kept (it's logged, never shown). */
        const val MAX_ERROR_CHARS = 300

        /**
         * What makes two builds of a card the same island: the config its page was built with ([islandConfig]: the card's
         * own, plus what it reads from HA's page in a view of [viewType]) and whether it fills the view. A rebuild that
         * only changed the theme, or other cards, hands the island over ([handOff]) instead of opening a new page. A
         * Bubble card's page built for a sections view is never handed to a masonry one (Greptile on #799), nor a page
         * built for a grid slot ([IslandGrid]: hui-card's `layout = "grid"`) to a card outside one. The slot's height
         * isn't part of it: the card that takes the page tells it its own ([gridMessage]) as the page reconnects.
         */
        fun keyOf(config: CardConfig, fillViewport: Boolean, viewType: String?, grid: IslandGrid? = null): String =
            (if (fillViewport) "fill:" else "card:") + (grid?.let { "grid:" } ?: "") + islandConfig(config.raw, viewType)

        /**
         * Whether the island page styles its card with the card's `card_mod` (card-mod loaded in it, or its plain style
         * applied there, [cardModFallback]): the native frame under it then takes only its surface, so an opacity, a
         * padding or a margin doesn't count twice.
         */
        fun stylesOwnCardMod(ctx: VitroCardContext, config: CardConfig): Boolean =
            IslandScripts.of(ctx.resources).cardMod || cardModFallback(ctx, config) != null

        /** A handed-off island's slot until the next build takes it: it serves nothing and drops what the page sends. */
        internal val PARKED = object : VitroIslandServer.SlotHandler {
            override val html: String get() = "<!DOCTYPE html>"
            override fun onConnected(send: (JSONObject) -> Unit) {}
            override fun onMessage(msg: JSONObject, send: (JSONObject) -> Unit) {}
            override fun onDisconnected(send: (JSONObject) -> Unit) {}
        }

        private const val AXIS_NONE = 0
        private const val AXIS_HORIZONTAL = 1
        private const val AXIS_VERTICAL = 2

        /** [WebIslandBridge.MAX_PAGE_SUBSCRIPTIONS] and [WebIslandBridge.MAX_FRONTEND_TAGS], by their names here. */
        const val MAX_PAGE_SUBSCRIPTIONS = WebIslandBridge.MAX_PAGE_SUBSCRIPTIONS
        const val MAX_FRONTEND_TAGS = WebIslandBridge.MAX_FRONTEND_TAGS

        // The island's page is built in WebIslandPage.kt (its scripts in the engine's resources, island/*.js) and the
        // bridge's messages in WebIslandBridge.kt: these keep the names the engine's code and tests call them by here.

        internal fun buildIslandHtml(
            ctx: VitroCardContext,
            config: CardConfig,
            fillViewport: Boolean = false,
            slotId: String = "s0",
            base: String = "",
            inherited: Map<String, String> = emptyMap(),
            grid: IslandGrid? = null,
            backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
        ): String = WebIslandPage.buildIslandHtml(ctx, config, fillViewport, slotId, base, inherited, grid, backdrop)

        internal val FRONTEND_WATCH_JS: String get() = WebIslandPage.FRONTEND_WATCH_JS
        fun decodeInlineModule(url: String): String? = WebIslandPage.decodeInlineModule(url)
        internal fun islandConfig(raw: JSONObject, viewType: String?): JSONObject = WebIslandPage.islandConfig(raw, viewType)
        internal fun languageMeta(language: String): JSONObject = WebIslandPage.languageMeta(language)
        internal fun panelUrlOf(pageUrl: String?): String = WebIslandPage.panelUrlOf(pageUrl)
        internal fun cardModFallback(ctx: VitroCardContext, config: CardConfig): String? = WebIslandPage.cardModFallback(ctx, config)
        internal fun themeCss(
            ctx: VitroCardContext,
            fillViewport: Boolean,
            inherited: Map<String, String> = emptyMap(),
            backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
        ): String = WebIslandPage.themeCss(ctx, fillViewport, inherited, backdrop)
        internal fun htmlAttr(s: String): String = WebIslandPage.htmlAttr(s)
        fun islandUser(user: JSONObject): JSONObject? = WebIslandPage.islandUser(user)
        internal val ISLAND_OVERFLOW_JS: String get() = WebIslandPage.ISLAND_OVERFLOW_JS
        internal val ISLAND_STORAGE_JS: String get() = WebIslandPage.ISLAND_STORAGE_JS
        internal val ISLAND_VIEWPORT_JS: String get() = WebIslandPage.ISLAND_VIEWPORT_JS
        internal val ISLAND_HELD_CLOCK_JS: String get() = WebIslandPage.ISLAND_HELD_CLOCK_JS
        internal const val INTER_FONT_FACE = WebIslandPage.INTER_FONT_FACE
        internal fun storageSeedScript(ctx: VitroCardContext): String = WebIslandPage.storageSeedScript(ctx)
        internal fun hostViewportScript(widthCss: Float, heightCss: Float): String = WebIslandPage.hostViewportScript(widthCss, heightCss)
        internal fun heldClockScript(): String = WebIslandPage.heldClockScript()
        internal fun backdropOf(ctx: VitroCardContext, fills: List<Int>): Backdrop = WebIslandPage.backdropOf(ctx, fills)
        internal fun over(top: Int, under: Int): Int = WebIslandPage.over(top, under)

        internal fun overflowMessage(endPx: Int, dp: Float, viewPx: Int = 0): JSONObject = WebIslandBridge.overflowMessage(endPx, dp, viewPx)
        internal fun trimMessage(trimCss: Float): JSONObject = WebIslandBridge.trimMessage(trimCss)
        internal fun gridMessage(slot: IslandGrid): JSONObject = WebIslandBridge.gridMessage(slot)
        internal fun gridOptionsOf(raw: JSONObject?): JSONObject? = WebIslandBridge.gridOptionsOf(raw)
        internal fun viewportMessage(widthCss: Float, heightCss: Float): JSONObject = WebIslandBridge.viewportMessage(widthCss, heightCss)
        internal fun frontendTags(raw: org.json.JSONArray?): List<String> = WebIslandBridge.frontendTags(raw)
        internal fun spillLine(bitmap: android.graphics.Bitmap, x: Int, y: Int, dp: Float): VitroIslandServer.Line =
            WebIslandBridge.spillLine(bitmap, x, y, dp)
        internal val NO_SPILL: VitroIslandServer.Line get() = WebIslandBridge.NO_SPILL
        internal fun placeMessage(dx: Int, dy: Int, w: Int, h: Int, dp: Float): JSONObject = WebIslandBridge.placeMessage(dx, dy, w, h, dp)
    }
}

/**
 * An island card's slot in a sections view's grid (`hui-grid-section.ts`): hui-card sets `layout = "grid"` on the card,
 * and a card with a fixed number of rows sits in a slot [heightCss] CSS px tall (`.card.fit-rows`), which the card's
 * own `height: 100%` fills (Mushroom's `ha-card`, centered in it). Null [heightCss]: the row is as tall as the card.
 */
data class IslandGrid(
    val heightCss: Float?,
    /**
     * hui-grid-section's `--row-size` and `--column-size` on the card's slot (the rows and columns HA sized it by; null
     * when HA sets none: `auto` rows, `full` columns), which cards read in their own CSS (Bubble Card's separator is
     * `--row-size` rows of `--row-height` tall).
     */
    val rowSize: Double? = null,
    val columns: Int? = null,
)
