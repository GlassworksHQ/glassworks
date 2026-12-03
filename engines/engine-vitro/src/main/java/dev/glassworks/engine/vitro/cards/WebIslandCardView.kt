/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaLocale
import android.util.Base64
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.island.IslandStrings
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.errorCardContent
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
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
    /** The card the island draws: its config, card_mod included, is what the island page receives. */
    internal val config: CardConfig,
    private val fillViewport: Boolean = false,
    /** The card's slot in a sections view's grid, as HA's grid section gives it ([IslandGrid]); null outside one. */
    private val grid: IslandGrid? = null,
    /**
     * The island of an earlier build of this very card ([keyOf] equal), which [handOff] gave up: this card takes its
     * page and slot instead of opening a new page, and restyles it to its own theme. Null opens a new page.
     */
    adopted: Island? = null,
) : CardSurface(ctx), IslandCard, CssMinContent {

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
    ) {
        fun close() {
            server.unregisterSlot(slotId)
            page.close()
        }
    }

    private val watchedEntities = CopyOnWriteArraySet<String>()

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

    /** True once the island left this card for good ([release]) or for its next build ([handOff]). */
    private var islandGone = false

    /** Whether the island's page is active ([setShown]); a new page starts active. */
    private var pageActive = true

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
    /** The senders of the bridge sockets open for this island (a replacement can connect before the old one closes). */
    private val senders = CopyOnWriteArraySet<(JSONObject) -> Unit>()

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
     * Orders a connection's snapshot before any patch for it. Declared before `init`: the bridge may connect while
     * the constructor still runs (init registers the slot and loads the page).
     */
    private val seedLock = Any()

    /**
     * Each open bridge's subscriptions, by the page's id for them, and what each bridge was told of the connection
     * last (`conn`). Under [seedLock]. Declared before `init` too: a page handed over runs already, and its bridge can
     * speak as soon as the slot answers to this card.
     */
    private val pageSubs = HashMap<(JSONObject) -> Unit, HashMap<Int, PageSub>>()
    private val sentConnected = HashMap<(JSONObject) -> Unit, Boolean>()

    /**
     * Sockets seeded before HA had answered for this card's entities: they're seeded again once it has. Under
     * [seedLock], and declared before `init` for the same reason as [pageSubs].
     */
    private val incompleteSeeds = LinkedHashSet<(JSONObject) -> Unit>()

    /** The connection watcher's handle: on for as long as the island is this card's, a move in the layout included. */
    @Volatile private var connectionWatch: (() -> Unit)? = null

    /** The config watcher's handle ([VitroCardContext.watchConfig]), with the same lifetime. */
    @Volatile private var configWatch: (() -> Unit)? = null

    /** Under [seedLock]: sockets seeded with no config before [configWatch] was on, and whether it has sent one since. */
    private val seededWithoutConfig = HashSet<(JSONObject) -> Unit>()
    private var configSent = false

    /**
     * Whether the card picks its entities at runtime (`auto-entities` filters, `button-card` JS templates, a card
     * that names none up front): such a card follows every entity in the store, not only the ones it read.
     */
    internal val followsAllEntities: Boolean by lazy {
        config.raw.has("filter") || referencedEntities().isEmpty()
    }

    /** The card walked `hass.states` (`watchAll`): it follows every entity from then on, as [followsAllEntities]. */
    @Volatile private var walksAllStates = false

    /** The page said once that the card needs HA's frontend (`needsFrontend`): later reports change nothing. */
    @Volatile private var needsFrontendSent = false

    /** The card read `hass.entities`, `devices`, `areas` or `floors`: the shared registry feed, until detached. */
    private val registriesAsked = java.util.concurrent.atomic.AtomicBoolean(false)
    private val registriesRelease = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)
    @Volatile private var detached = false

    /** The last registries the feed gave (under [seedLock]): a socket that connects later gets them after its snapshot. */
    private var registries: JSONObject? = null

    /**
     * What the page paints under its card ([backdropHere]): what lies under the island on the panel. Written on the main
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
                        if (overflowEndPx > 0 || overflowEndCss > 0f) send(overflowMessage(overflowEndPx, ctx.dp))
                        send(themeMessage())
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
                        ctx.main.post { sendPlace(force = true) }
                        // What earlier cards spill onto the island, drawn now for this page, under its card
                        // ([IslandSpill]): rendered on the main thread, sent to every page of the slot.
                        ctx.main.post { spill.pageConnected() }
                    }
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
                    synchronized(seedLock) { incompleteSeeds -= send }
                }
            }
            // The earlier build's page, if its slot is still there: the slot now answers to this card.
            val kept = adopted?.takeIf { server.replaceSlot(it.slotId, handler) }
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
                    if (kept.walksAllStates) {
                        walksAllStates = true
                        ctx.watchAllEntities()
                    }
                    if (kept.registriesAsked) askRegistries()
                }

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


    /**
     * The icon HA's `ha-state-icon` draws for [state] with no icon of its own set: the registry's, the integration's
     * or device class's icon for this state, else the domain's ([MdiIcons.resolveIconName], HA's icon data as Vitro's
     * own cards draw it). The island's stand-in `ha-state-icon` reads it from the `icons` beside each state; null
     * when the state names its own `icon` attribute, which the stand-in reads first.
     */
    private fun islandIcon(state: dev.glassworks.engine.vitro.data.EntityState): String? =
        if (state.attributes["icon"] != null) null else dev.glassworks.engine.vitro.ui.MdiIcons.resolveIconName(null, state)

    private fun referencedEntities(): Set<String> {
        val syntheticView = ViewConfig(0, "", null, null, "panel", null, null, 1, emptyList(), listOf(config), emptyList())
        return CardRouter.referencedEntities(syntheticView)
    }

    /**
     * The `snapshot` an island gets when its socket connects, empty too: every entity in the store, as HA's own
     * frontend hands every card the whole `hass.states`, so filter and template cards find what they look for. It
     * replaces the island's states, so an entity removed while the bridge was down doesn't linger.
     */
    internal fun seedInitialStates(send: (JSONObject) -> Unit) {
        watchedEntities.addAll(referencedEntities())
        val seed = JSONObject()
        val icons = JSONObject()
        // In HA's `hass.states` order: a card that walks it (auto-entities) lists what it finds in that order.
        for (state in ctx.store.ordered()) {
            seed.put(state.entityId, state.toHassJson())
            islandIcon(state)?.let { icons.put(state.entityId, it) }
        }
        val complete = statesComplete()
        // Not HA's answer yet (the store fills as HA's snapshot lands): the page waits to make its card, and this
        // socket gets the whole store again once it is ([completeSeeds]).
        if (!complete) incompleteSeeds += send
        send(JSONObject().put("type", "snapshot").put("states", seed).put("icons", icons).put("complete", complete))
    }

    /**
     * True when HA has answered for every entity the card names (a state, or HA's word that it has none); for a card
     * that names none (a filter, a clock), once HA's answer is in at all. The snapshot the card may be made with, as HA's
     * frontend makes cards once `hass.states` is in.
     */
    internal fun statesComplete(): Boolean {
        val refs = referencedEntities()
        return if (refs.isEmpty()) ctx.store.anyAnswered else refs.all(ctx.store::isAnswered)
    }

    /** Under [seedLock]: the sockets still waiting for HA's answer get it once it's in. */
    private fun completeSeeds() {
        if (incompleteSeeds.isEmpty() || !statesComplete()) return
        val waiting = incompleteSeeds.filter { it in senders }
        incompleteSeeds.clear()
        waiting.forEach { seedInitialStates(it) }
    }

    /**
     * The `patch` for a batch of [changed] entities, or null when none concern this island. A card that follows
     * every entity gets them all (a removed one as `null`); any other card only the ones it watches.
     */
    internal fun patchFor(changed: Set<String>): JSONObject? {
        val patch = JSONObject()
        val icons = JSONObject()
        for (eid in changed) {
            if (!followsAllEntities && !walksAllStates && eid !in watchedEntities) continue
            val state = ctx.store[eid]
            // A removed entity goes as null, for a watched one too, so the card doesn't keep a stale state.
            patch.put(eid, state?.toHassJson() ?: JSONObject.NULL)
            icons.put(eid, state?.let(::islandIcon) ?: JSONObject.NULL)
        }
        if (patch.length() == 0) return null
        return JSONObject().put("type", "patch").put("states", patch).put("icons", icons)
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

    internal fun handleIslandMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
        when (msg.optString("type")) {
            "watch" -> {
                val id = msg.optString("entity_id", "")
                if (id.isBlank()) return
                // Under the observer's lock: the value read here goes out before any newer patch for it, never after.
                val added = synchronized(seedLock) {
                    if (!watchedEntities.add(id)) return
                    ctx.store[id]?.let { state ->
                        send(JSONObject().put("type", "patch").put("states", JSONObject().put(id, state.toHassJson()))
                            .put("icons", JSONObject().put(id, islandIcon(state) ?: JSONObject.NULL)))
                    }
                    true
                }
                // Read at runtime, beyond what the config names: the entity subscription takes it in.
                if (added && !followsAllEntities) ctx.watchEntity(id)
            }
            "watchAll" -> {
                // Every change reaches the card now, and its view follows every entity while it shows, so the
                // states it walks are all of HA's, as in HA's frontend.
                walksAllStates = true
                ctx.watchAllEntities()
            }
            "registries" -> askRegistries()
            // The page couldn't make the card (HA's createCardElement would show its error card): this card is HA's
            // error card from now on, natively.
            "cardError" -> {
                val message = msg.optString("message").take(MAX_ERROR_CHARS).ifBlank { "Configuration error" }
                // A script that hasn't defined the card yet may still: HA's error card shows meanwhile, and the page
                // stays for it. Anything else (a setConfig that threw) is that error card for good.
                if (msg.optBoolean("waiting", false)) ctx.main.post { showWaitingError(message) }
                else ctx.main.post { fail("island", IslandCardError(message)) }
                // HA's error card stands in its place, at the error card's size in a sections grid.
                ctx.main.post { gridAnswered(HaGridSize.errorCardOptions()) }
            }
            // hui-card's getElementGridOptions, which HA's grid section sizes the card's slot by: as the card answered.
            "gridOptions" -> {
                val options = gridOptionsOf(msg.optJSONObject("options")) ?: return
                ctx.main.post { if (failure == null && waitingError == null) gridAnswered(options) }
            }
            // The late script arrived: the page makes the card, which takes the error card's place.
            "cardDefined" -> ctx.main.post { scriptArrived() }
            // The card draws with elements of HA's frontend this page doesn't have (frontend-watch.js): its view
            // goes to HA's frontend, as a view with a built-in card Vitro doesn't draw does ([VitroCardContext.needsFrontend]).
            "needsFrontend" -> {
                val tags = frontendTags(msg.optJSONArray("tags"))
                if (tags.isEmpty() || needsFrontendSent) return
                needsFrontendSent = true
                // The custom cards that draw them (a stack's inner card, not the stack), as `custom:` types: only
                // ones this island's config holds, so a page can't name a card it doesn't draw.
                val mine = customTypes(config.raw)
                val owners = frontendTags(msg.optJSONArray("cards")).map { "custom:$it" }.filter { it in mine }
                ctx.main.post { ctx.needsFrontend(config, tags, owners) }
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
                ctx.main.post {
                    if (box == null) spill.setCover(0f, 0f, 0f, 0f, null, ctx.dp)
                    else spill.setCover(box[0], box[1], box[2], box[3], box.copyOfRange(4, 8), ctx.dp)
                    // What the spill draws changed with it: rendered again now, not on the island's next frame.
                    spill.check()
                }
            }
            "cardSize" -> {
                // The card's getCardSize, which HA's masonry view weighs it by ([IslandCardSizes]).
                val size = msg.optDouble("size", 1.0).takeIf { it.isFinite() && it >= 0 } ?: 1.0
                ctx.main.post { ctx.islandCardSize(config, size) }
            }
            "callService" -> {
                val domain = msg.optString("domain", "")
                val service = msg.optString("service", "")
                if (domain.isNotEmpty() && service.isNotEmpty()) {
                    ctx.callService(domain, service, msg.optJSONObject("data"), null)
                }
            }
            "callWs" -> {
                val callId = msg.optInt("id", -1)
                val inner = msg.optJSONObject("msg") ?: return
                ctx.callWs(inner) { ok, result, error ->
                    val reply = JSONObject().put("type", "wsReply").put("id", callId).put("ok", ok)
                    if (ok) reply.put("result", result ?: JSONObject.NULL)
                    else reply.put("error", error ?: JSONObject().put("message", "callWS failed"))
                    send(reply)
                }
            }
            "subscribe" -> {
                val sid = msg.optInt("sid", -1)
                val inner = msg.optJSONObject("msg") ?: return
                if (sid <= 0 || inner.optString("type").isEmpty()) return
                synchronized(seedLock) {
                    val mine = pageSubs.getOrPut(send) { HashMap() }
                    if (sid in mine) return
                    // One budget for the island, whatever number of bridges its page opens.
                    if (pageSubs.values.sumOf { it.size } >= MAX_PAGE_SUBSCRIPTIONS) {
                        send(subError(sid, JSONObject().put("code", "too_many_subscriptions").put("message", "Too many subscriptions")))
                        return
                    }
                    val sub = PageSub(send, sid, inner, msg.optBoolean("resubscribe", true))
                    mine[sid] = sub
                    startSub(sub)
                }
            }
            "unsubscribe" -> {
                val sid = msg.optInt("sid", -1)
                val sub = synchronized(seedLock) { pageSubs[send]?.remove(sid) } ?: return
                sub.cancel()
            }
            // The card threw on something this page lacks (a `hass` member, an HA element's method) and drew
            // nothing: its view goes to HA's frontend, as for `needsFrontend`, instead of an empty card.
            "cardBroken" -> {
                if (needsFrontendSent) return
                needsFrontendSent = true
                val member = msg.optString("member", "").takeIf { MEMBER_NAME.matches(it) }
                val reason = if (member != null) {
                    "a `${config.type}` card that stopped on `$member`, which an island page doesn't have"
                } else {
                    "a `${config.type}` card that failed in an island page and drew nothing"
                }
                ctx.main.post { ctx.islandFailed(config, reason) }
            }
            // `hass.auth.refreshAccessToken()`: the page gets the sign-in the panel holds now. The panel's own client
            // renews the token (a reconnect, [VitroCardContext.watchToken]); a card can't make it renew one sooner.
            "refreshToken" -> synchronized(seedLock) {
                sendTokenIfChanged()
                // The reply names the request: an `auth` the page gets otherwise (a seed, a new token) settles nothing.
                send(
                    JSONObject().put("type", "auth").put("token", currentToken()).put("user", currentUser() ?: JSONObject.NULL)
                        .put("rid", msg.optInt("rid", 0)),
                )
            }
            "moreInfo" -> {
                val id = msg.optString("entity_id", "")
                if (id.isNotBlank()) ctx.main.post { ctx.openMoreInfo(id) }
            }
            "action" -> {
                // An action with a `confirmation`: the native dialog asks first, as it does for native cards.
                val action = msg.optJSONObject("action") ?: return
                val entity = msg.optString("entity", "").ifEmpty { null }
                ctx.main.post { ctx.performAction(ActionConfig.parse(action), entity) }
            }
            "navigate" -> {
                // A card's `navigate` action / `history.pushState` + `location-changed` inside the island:
                // the path is a dashboard path (`/lovelace/1`), handed to Vitro's own navigation. `replace`: HA's
                // `navigate(path, {replace: true})` (`navigation_replace`), no step in the history.
                // Never with the island server's capability: Home Assistant (and its page's address) never see it.
                val raw = msg.optString("path", "").trim()
                val path = ctx.islandServer?.withoutCap(raw) ?: raw
                val go = if (msg.optBoolean("replace", false)) ctx.navigateReplace else ctx.navigate
                if (path.isNotEmpty() && !path.startsWith("/__vitro/")) ctx.main.post { go(path) }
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
        pageActive = shown
        islandPage?.setActive(shown)
    }

    /**
     * Gives the island up for the next build of this card (the view is being built again), or null when it has none.
     * The page leaves this card; its slot stays until that build takes it ([Island]) or [Island.close] ends it. Until
     * then the slot answers to no card: what the page sends meanwhile reaches nothing.
     */
    override fun handOff(): Island? {
        if (islandGone) return null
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
        releaseRegistries()
        endPageSubs()
        server.replaceSlot(id, PARKED)
        val height = pageHeight(page.view)
        removeView(page.view)
        senders.clear()
        islandPage = null
        slotId = null
        // What the page asked for once, and won't ask again: the next card keeps it up.
        return Island(
            keyOf(config, fillViewport, ctx.viewType, grid), page, id, height, server, walksAllStates, registriesAsked.get(), pageActive,
            islandUrl, documentRan, minContentCss, overflowEndCss, overflowBottomCss,
        )
    }

    /** Holds the shared registry feed for the page, once, until the island leaves this card. */
    private fun askRegistries() {
        if (!registriesAsked.compareAndSet(false, true)) return
        val release = ctx.watchRegistries { set ->
            synchronized(seedLock) {
                registries = set
                val msg = registriesMessage(set)
                senders.forEach { it(msg) }
            }
        }
        registriesRelease.set(release)
        // Gone while the feed was being asked for: give it back at once.
        if (detached) releaseRegistries()
    }

    private fun releaseRegistries() {
        registriesRelease.getAndSet(null)?.invoke()
    }

    /** Closes the island for good: its slot goes and its page ([Page.close]) stops. Main thread; once. */
    override fun release() {
        ctx.main.removeCallbacks(releaseIfDetached)
        ctx.main.removeCallbacks(giveUpWaiting)
        if (islandGone) return
        islandGone = true
        detached = true
        releaseRegistries()
        endPageSubs()
        senders.clear()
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
    private fun gridAnswered(options: JSONObject) {
        if (grid == null || gridOptions?.toString() == options.toString()) return
        gridOptions = options
        IslandCardSizes.recordGrid(config.raw, options)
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
        super.onAttachedToWindow()
        ctx.main.removeCallbacks(releaseIfDetached)
        // Where it sits decides what the page paints under its card (a stack-in-card's fill, or the view's).
        updateBackdrop()
        if (!fillViewport) {
            viewTreeObserver.addOnPreDrawListener(placeWatch)
            viewTreeObserver.addOnGlobalLayoutListener(layoutWatch)
        }
        // Into a card that already has a layer (a child made later in a card of fixed size): off it, or it's blank.
        dev.glassworks.engine.vitro.ui.VitroView.liftLayersAbove(this)
        // Back from a move (the observer was off while detached): the page catches up on what changed meanwhile.
        // The token watcher was off too: a token that arrived meanwhile goes first, then the states.
        if (wasDetached && !islandGone) synchronized(seedLock) {
            sendTokenIfChanged()
            senders.forEach { seedInitialStates(it) }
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
     * One `hass.connection.subscribeMessage` of a page ([sid], its own id): the command, whether it starts again after
     * a reconnect (`resubscribe`, true unless the card said otherwise), and its subscription on HA's connection.
     */
    private inner class PageSub(
        val send: (JSONObject) -> Unit,
        val sid: Int,
        val msg: JSONObject,
        val resubscribe: Boolean,
    ) {
        /** The subscription on HA's connection now; null while it waits for one (no connection yet, or it dropped). */
        var handle: (() -> Unit)? = null
        /** Bumped by every start, so an event or error of an earlier one is dropped. Under [seedLock]. */
        var generation = 0
        /** True once HA accepted it and the page was told (`subAck`), which happens once. */
        var acked = false

        /** Whether [generation] is this subscription's latest start and the page still has it. Under [seedLock]. */
        fun current(gen: Int) = gen == generation && pageSubs[send]?.get(sid) === this

        /** Ends its subscription on HA's connection, if it has one: its events and errors are dropped from now on. */
        fun cancel() {
            val h = synchronized(seedLock) { generation++; handle.also { handle = null } }
            h?.let { runCatching { it() } }
        }
    }


    /**
     * Starts [sub] on HA's connection. Its events go to its page as `subEvent`; the page hears `subAck` once HA
     * accepted it, or `subError` when HA refused it. One that can't start now (no connection, a failed write, or a
     * connection that dropped before HA answered) waits for the connection to come back ([connectionChanged]). Under
     * [seedLock].
     */
    private fun startSub(sub: PageSub) {
        val gen = ++sub.generation
        var waits = false
        var refused = false
        val handle = ctx.subscribeWsStarted(
            sub.msg,
            {
                synchronized(seedLock) {
                    if (sub.current(gen) && !sub.acked) {
                        sub.acked = true
                        sub.send(JSONObject().put("type", "subAck").put("sid", sub.sid))
                    }
                }
            },
            { ev ->
                synchronized(seedLock) {
                    if (sub.current(gen)) sub.send(JSONObject().put("type", "subEvent").put("sid", sub.sid).put("event", ev))
                }
            },
            { err ->
                synchronized(seedLock) {
                    if (!sub.current(gen)) return@synchronized
                    val code = err?.optString("code")
                    if (err == null || code == HaDashboardClient.DISCONNECTED || code == HaDashboardClient.SEND_FAILED) {
                        // HA never had it, or lost it with the connection: it starts when the connection is back.
                        sub.handle = null
                        waits = true
                    } else {
                        pageSubs[sub.send]?.remove(sub.sid)
                        sub.handle = null
                        refused = true
                        sub.send(subError(sub.sid, err))
                    }
                }
            },
        )
        if (refused || !sub.current(gen)) return
        if (waits) return
        // Kept while HA hasn't answered too: the page can still end it.
        sub.handle = handle
    }

    /**
     * The connection to HA is [up] or down: the pages hear of it (`conn`). Back up, the subscriptions HA dropped with
     * the old connection start on the new one: every one that waits, and those that resubscribe; the others end, as
     * in HA's own client. Each bridge that wasn't told this yet hears it. Under [seedLock].
     */
    private fun connectionChanged(up: Boolean) {
        val ended = ArrayList<PageSub>()
        for (subs in pageSubs.values) {
            for (sub in subs.values.toList()) {
                if (!up) {
                    // HA drops a connection's subscriptions with it: nothing to cancel on the next one.
                    sub.generation++
                    sub.handle = null
                    continue
                }
                if (sub.handle != null) continue
                if (!sub.acked || sub.resubscribe) {
                    sub.handle?.let { old -> sub.handle = null; runCatching { old() } }
                    startSub(sub)
                } else {
                    subs.remove(sub.sid)
                    ended += sub
                    sub.send(JSONObject().put("type", "subEnd").put("sid", sub.sid))
                }
            }
        }
        ended.forEach { s -> s.handle?.let { runCatching { it() } }; s.handle = null }
        val msg = connMessage(up, ctx.haConnectionEpoch())
        for (send in senders) {
            if (sentConnected[send] == up) continue
            sentConnected[send] = up
            send(msg)
        }
    }


    /** Ends every page subscription of this island (it leaves its card): HA keeps none for a page nobody serves. */
    private fun endPageSubs() {
        connectionWatch?.invoke()
        connectionWatch = null
        configWatch?.invoke()
        configWatch = null
        val all = synchronized(seedLock) {
            sentConnected.clear()
            pageSubs.values.flatMap { it.values }.also { pageSubs.clear() }
        }
        all.forEach { it.cancel() }
    }

    /**
     * The page draws the card's whole `ha-card`, its border included, so it fills this card from its outer edge, as
     * the card's `ha-card` fills its slot in HA. Laid out inside the frame's border, the page sat one border in, with
     * the frame's border drawn round its own: a second outline, and the card that much taller.
     */
    override val contentInsideBorder: Boolean get() = false

    /**
     * What lies under the island where it sits now (main thread): the view's background, under the fills of the cards
     * round the island. stack-in-card takes its cards' own backgrounds off, so HA shows the stack's `ha-card` under
     * them, not the view. A fill that isn't one color (a gradient) ends the walk: what's under it stays the view's.
     */
    private fun backdropHere(): Backdrop {
        val fills = ArrayList<Int>() // nearest first
        var p = parent
        while (p is android.view.View) {
            if (p is CardSurface) {
                val fill = p.surfaceFill() ?: break
                fills += fill
                if (android.graphics.Color.alpha(fill) == 0xFF) break
            }
            p = p.parent
        }
        return backdropOf(ctx, fills)
    }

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
        val msg = overflowMessage(want, ctx.dp)
        synchronized(seedLock) { senders.forEach { it(msg) } }
    }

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
        val now = backdropHere()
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

    override fun onMadeSeamless(keepBackground: Boolean, keepRadius: Boolean, keepBoxShadow: Boolean, keepMargin: Boolean) {
        stackKeep = JSONObject().put("background", keepBackground).put("border_radius", keepRadius)
            .put("box_shadow", keepBoxShadow).put("margin", keepMargin)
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

    /** The token and the user (`hass.user`, as JSON text) sent to the page last (under [seedLock]). */
    private var sentToken: String? = null
    private var sentUser: String? = null

    private fun currentToken(): String = ctx.accessToken().orEmpty()

    /** The signed-in user as the island's `hass.user` has it, or null while Home Assistant hasn't said. */
    private fun currentUser(): JSONObject? = islandUser(ctx.haUser())

    /**
     * Sends the current sign-in to the open bridges if its token or its user isn't the one sent last: a page kept
     * across a reconnect, or a sign-in to another account, follows it. Under [seedLock].
     */
    private fun sendTokenIfChanged() {
        if (senders.isEmpty()) return
        val token = currentToken()
        val user = currentUser()
        if (token != sentToken || user?.toString() != sentUser) {
            val msg = authMessage(token, user)
            senders.forEach { it(msg) }
        }
    }

    /** The bridge message with the sign-in the page's own requests use, and its user (null: not known yet). */
    private fun authMessage(token: String, user: JSONObject?): JSONObject {
        sentToken = token
        sentUser = user?.toString()
        return JSONObject().put("type", "auth").put("token", token).put("user", user ?: JSONObject.NULL)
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
        /** The most `hass.connection` subscriptions one page holds on HA's connection at once. */
        const val MAX_PAGE_SUBSCRIPTIONS = 64

        /**
         * How long an island page waits for a card's late script once HA's error card shows ([showWaitingError]): a
         * cold cache on a slow panel takes seconds, not minutes.
         */
        internal const val SCRIPT_WAIT_MS = 120_000L

        private const val TAG = "VitroIsland"

        /** An island grows to this many screens at most ([islandHeightPx]). */
        internal const val MAX_SCREENS = 3

        /** The least an island may grow to, in CSS px, on a short screen ([islandHeightPx]). */
        internal const val MIN_CAP_CSS = 1200

        /** A member name a `cardBroken` report may name in the log: a JavaScript identifier, nothing more. */
        private val MEMBER_NAME = Regex("""^[A-Za-z_$][A-Za-z0-9_$]{0,63}$""")

        /** HA's right-to-left languages (its translationMetadata's `isRTL`). */
        private val RTL_LANGUAGES = setOf("ar", "he", "fa", "ur", "ckb", "yi", "dv", "ps")

        /**
         * `translationMetadata.translations[language]` for an island: the language's own name for itself and whether
         * it reads right to left, as HA's frontend has them.
         */
        internal fun languageMeta(language: String): JSONObject {
            val base = language.substringBefore('-').lowercase(java.util.Locale.ROOT)
            val locale = java.util.Locale.forLanguageTag(language)
            val own = runCatching { locale.getDisplayLanguage(locale) }.getOrNull()
                ?.takeIf { it.isNotBlank() && !it.equals(base, ignoreCase = true) }
                ?.let { name -> name.substring(0, 1).uppercase(locale) + name.substring(1) }
            return JSONObject().put("nativeName", own ?: language).put("isRTL", base in RTL_LANGUAGES)
        }

        /** HA's `hass.panelUrl` for a dashboard at [pageUrl]: its first path segment (`lovelace`, `dashboard-wall`). */
        internal fun panelUrlOf(pageUrl: String?): String =
            pageUrl?.let { runCatching { java.net.URI(it).path }.getOrNull() }
                ?.trim('/')?.substringBefore('/')?.takeIf { it.isNotEmpty() } ?: "lovelace"

        /** The bridge message with Home Assistant's config (`hass.config`). */
        internal fun configMessage(config: JSONObject): JSONObject = JSONObject().put("type", "config").put("config", config)

        /**
         * What hui-grid-section gives a card's slot in CSS (`hui-grid-section.ts`): its row height and gaps (on the
         * section, inherited), and `--row-size` and `--column-size` when HA sets them. Cards read them (Bubble Card).
         */
        internal fun gridSlotCss(slot: IslandGrid): String = buildString {
            append(" --row-height: var(--ha-section-grid-row-height, 56px); --row-gap: var(--ha-section-grid-row-gap, 8px);")
            append(" --column-gap: var(--ha-section-grid-column-gap, 8px);")
            slot.rowSize?.let { append(" --row-size: ${cssNumber(it)};") }
            slot.columns?.let { append(" --column-size: $it;") }
        }

        private fun cssNumber(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

        /**
         * The card's slot in a sections grid ([IslandGrid]): its height in CSS px (null: as tall as the card), and
         * hui-grid-section's `--row-size` and `--column-size` on it (null: unset).
         */
        internal fun minContentMessage(): JSONObject = JSONObject().put("type", "minContent")

        /**
         * The most a page's card may run past its end that the island shows, CSS px: a bound on a page's word, a
         * screen's width. The dashboard's edge ([roomPastEnd]) bounds it on a panel long before.
         */
        internal const val MAX_OVERFLOW_CSS = 2048.0

        /**
         * The bridge message that tells the page how far its view reaches past the card's end ([endPx] device px, as CSS
         * px): the page keeps its card the viewport's width less it ([ISLAND_OVERFLOW_JS]).
         */
        internal fun overflowMessage(endPx: Int, dp: Float): JSONObject =
            JSONObject().put("type", "overflow").put("end", if (endPx > 0) Math.round(endPx / dp * 100.0) / 100.0 else 0.0)

        /**
         * The bridge message that tells the page its card is [trimCss] CSS px narrower than the island's whole device px
         * ([exactTrimCss]): the page keeps its card the viewport's width less it, and less any overflow ([ISLAND_OVERFLOW_JS]).
         */
        internal fun trimMessage(trimCss: Float): JSONObject =
            JSONObject().put("type", "trim").put("trim", Math.round(trimCss * 1000.0) / 1000.0)

        /**
         * How the page lets its card's content show past the card's end (#1296). HA's `ha-card` doesn't clip, so on HA's
         * page a forecast column wider than a 150 px card shows past it; an island's page is a viewport the card's size,
         * and a page paints nothing outside its viewport.
         *
         * - `vitroOverflowEnd(mount, direction)`: how far the content runs past `#mount`'s end, CSS px rounded up. An
         *   element's `scrollWidth` is its scrollable overflow, through its shadow roots, short of whatever clips on the
         *   way (a box whose `overflow` isn't visible), as the parts of HA's card that show past it. Left to right only:
         *   a page laid out right to left reports none (its overflow is on the left, past where the view starts).
         * - `vitroPinMount(mount)`: before the page reports a new overflow, its card keeps the width it has, whichever
         *   comes first of the panel's answer and the view's new size.
         * - `vitroOverflowGiven(mount, end)`: the panel's answer, the view reaching `end` CSS px past the card: the card
         *   is the viewport's width less it, and follows it from then on.
         * - `vitroTrimGiven(mount, trim)`: the card is `trim` CSS px narrower than the island's whole device px
         *   ([trimMessage]), less again, as the grid cell it sits in is on HA's page.
         * - `vitroOverflowBottom(mount, fixed)`: how far the content runs past `#mount`'s bottom, CSS px rounded up, when
         *   the grid gives `#mount` a fixed height (`fixed`). HA's grid section gives a card with `grid_options.rows` that
         *   height and doesn't clip it, so a taller card draws over the next row. Nothing to pin: `#mount`'s height is
         *   the slot's in px, so the card lays out the same in a taller viewport. An `auto` slot is the card's height, and
         *   reports none.
         */
        internal const val ISLAND_OVERFLOW_JS = """
function vitroOverflowEnd(mount, direction) {
  if (!mount || direction === 'rtl') return 0;
  const over = (Number(mount.scrollWidth) || 0) - (Number(mount.clientWidth) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
function vitroPinMount(mount) {
  const w = mount.getBoundingClientRect().width || 0;
  if (w > 0) mount.style.width = w + 'px';
}
let vitroMountEnd = 0;
let vitroMountTrim = 0;
function vitroMountWidth(mount) {
  const less = Math.round((vitroMountEnd + vitroMountTrim) * 1000) / 1000;
  mount.style.width = less > 0 ? 'calc(100% - ' + less + 'px)' : '';
}
function vitroOverflowGiven(mount, end) {
  const e = Number(end);
  vitroMountEnd = Number.isFinite(e) && e > 0 ? e : 0;
  vitroMountWidth(mount);
}
function vitroTrimGiven(mount, trim) {
  const t = Number(trim);
  vitroMountTrim = Number.isFinite(t) && t > 0 && t < 1 ? t : 0;
  vitroMountWidth(mount);
}
function vitroOverflowBottom(mount, fixed) {
  if (!mount || !fixed) return 0;
  const over = (Number(mount.scrollHeight) || 0) - (Number(mount.clientHeight) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
"""

        internal fun gridMessage(slot: IslandGrid): JSONObject =
            // To a hundredth of a CSS px: a Float's 43.2 is 43.20000076… as a Double.
            JSONObject().put("type", "grid").put("height", slot.heightCss?.let { Math.round(it * 100.0) / 100.0 } ?: JSONObject.NULL)
                .put("rowSize", slot.rowSize ?: JSONObject.NULL).put("columns", slot.columns ?: JSONObject.NULL)

        /**
         * A page's `getGridOptions()` answer, kept to HA's `LovelaceGridOptions`: each key a finite number of at most
         * [MAX_GRID_VALUE], or `"full"` (columns) or `"auto"` (rows). Null when it isn't an object.
         */
        internal fun gridOptionsOf(raw: JSONObject?): JSONObject? {
            raw ?: return null
            val out = JSONObject()
            for (k in HaGridSize.GRID_KEYS) {
                when (val v = raw.opt(k)) {
                    is Number -> v.toDouble().takeIf { it.isFinite() && it >= 0 && it <= MAX_GRID_VALUE }?.let { out.put(k, if (it == Math.floor(it)) it.toInt() else it) }
                    is String -> if ((k == "columns" && v == "full") || (k == "rows" && v == "auto")) out.put(k, v)
                }
            }
            return out
        }

        /** The largest grid value a page's answer may give ([gridOptionsOf]): far past any grid's 48 columns or a screen of rows. */
        private const val MAX_GRID_VALUE = 1000.0

        /** The bridge message that says whether the connection to Home Assistant is up (`hass.connected`). */
        internal fun connMessage(up: Boolean, epoch: Long = 0L): JSONObject =
            JSONObject().put("type", "conn").put("connected", up).put("epoch", epoch)

        /** The bridge message that tells the page HA refused subscription [sid] (with HA's [error]). */
        internal fun subError(sid: Int, error: JSONObject): JSONObject =
            JSONObject().put("type", "subError").put("sid", sid).put("error", error)

        /** The most of an island's error message kept (it's logged, never shown). */
        const val MAX_ERROR_CHARS = 300

        /** The most tags a `needsFrontend` report keeps: they only name the reason in the log. */
        const val MAX_FRONTEND_TAGS = 12

        /** A custom element's name as the island reports it: lower case, with a hyphen, nothing a log can't hold. */
        private val ELEMENT_TAG = Regex("""^[a-z][a-z0-9]*(?:-[a-z0-9]+)+$""")

        /** The tags of a `needsFrontend` report that are element names, sorted and capped ([MAX_FRONTEND_TAGS]). */
        internal fun frontendTags(raw: org.json.JSONArray?): List<String> {
            if (raw == null) return emptyList()
            return (0 until raw.length()).mapNotNull { raw.opt(it) as? String }
                .filter { it.length <= 64 && ELEMENT_TAG.matches(it) }
                .distinct().sorted().take(MAX_FRONTEND_TAGS)
        }

        /** Every `custom:` card type in [raw], its nested cards' included (a stack's `cards`, a wrapper's `card`). */
        internal fun customTypes(raw: Any?): Set<String> {
            val out = HashSet<String>()
            fun walk(v: Any?) {
                when (v) {
                    is JSONObject -> {
                        v.optString("type").takeIf { it.startsWith("custom:") }?.let { out += it }
                        v.keys().forEach { walk(v.opt(it)) }
                    }
                    is org.json.JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                }
            }
            walk(raw)
            return out
        }

        /**
         * The island page's watch for HA frontend elements a card draws with but the page lacks (`frontend-watch.js`,
         * a resource next to this class's package), read once.
         */
        internal val FRONTEND_WATCH_JS: String by lazy {
            WebIslandCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/island/frontend-watch.js")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("frontend-watch.js is missing from the engine's resources")
        }

        /** HA's formatDuration for the island page's state text (`format-duration.js`, next to `frontend-watch.js`), read once. */
        internal val FORMAT_DURATION_JS: String by lazy {
            WebIslandCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/island/format-duration.js")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("format-duration.js is missing from the engine's resources")
        }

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
         * The card's own `card_mod` style that its island page applies itself, as card-mod puts a plain style in the
         * card's shadow root: when the page loads no card-mod (a panel that loads card-mod as `frontend:
         * extra_module_url`, as card-mod's own docs advise, rather than as a Lovelace resource), and only a plain style,
         * since a template needs HA to render it. Null when card-mod in the page applies it, or there is none.
         */
        internal fun cardModFallback(ctx: VitroCardContext, config: CardConfig): String? {
            if (IslandScripts.of(ctx.resources).cardMod) return null
            return ThemeResolver.cardModStyleString(config.raw.optJSONObject("card_mod"))?.takeIf { "{{" !in it && "{%" !in it }
        }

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

        /**
         * The island's theme: its variables, and for a full-viewport island the page's background. A full-viewport
         * island is the view: under a card shorter than the screen the theme's background shows, as in HA's panel
         * view, not the white GeckoView draws behind a transparent page. A theme change sends it again. `html:root`
         * outranks the page's own `html, body { background: transparent }`, which comes after this block.
         */
        internal fun themeCss(
            ctx: VitroCardContext,
            fillViewport: Boolean,
            inherited: Map<String, String> = emptyMap(),
            backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
        ): String {
            val vars = ctx.theme.toCssRootBlock(inherited)
            if (fillViewport) return vars + "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }\n"
            // An inline island paints what lies under it on the panel itself: Gecko gives a page an opaque canvas (white
            // where the page is transparent), so a page can't show the views under it. Over one opaque color (the
            // view's, or a stack-in-card's fill) it paints that color. Translucent edges came out light on the panel
            // (Bubble Card's slider ends), and a card on a gradient or a picture showed as a white box.
            backdrop.color?.let { return vars + "html:root { background-color: ${ctx.theme.hex(it)}; }\n" }
            // On a view that isn't one color, the view's own background as HA's view draws it (fixed to the screen),
            // on a box the size of the view placed where the island sits on it ([placeMessage]: the page's
            // `--vitro-backdrop-*`), with the translucent fills of the cards round the island over it.
            val base = vars + "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }\n"
            val css = ctx.theme.backgroundCss?.takeIf { c -> c.none { it == '<' || it == '{' || it == '}' || it == ';' } } ?: return base
            val layers = backdrop.fills.joinToString("") { "linear-gradient(${rgba(it)}, ${rgba(it)}), " }
            return base + "html:root::before { content: ''; position: fixed; z-index: -1; pointer-events: none; " +
                "left: var(--vitro-backdrop-x, 0px); top: var(--vitro-backdrop-y, 0px); " +
                "width: var(--vitro-backdrop-w, 100vw); height: var(--vitro-backdrop-h, 100vh); " +
                "background: $layers$css; background-attachment: scroll; }\n"
        }

        /** A color as CSS `rgba()`, its alpha to a thousandth. */
        private fun rgba(c: Int): String = String.format(
            java.util.Locale.ROOT, "rgba(%d, %d, %d, %.3f)",
            android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c), android.graphics.Color.alpha(c) / 255f,
        )

        /**
         * A page's `cover` message as x, y, width, height and the four corners' radii (top left first, clockwise), CSS
         * px; null when it has no box, or any number isn't a finite one within a screen's reach.
         */
        internal fun coverOf(msg: JSONObject): FloatArray? {
            val r = msg.optJSONArray("r") ?: return null
            if (r.length() != 4) return null
            val out = FloatArray(8)
            val keys = arrayOf("x", "y", "w", "h")
            for (k in 0 until 8) {
                val v = if (k < 4) msg.optDouble(keys[k], Double.NaN) else r.optDouble(k - 4, Double.NaN)
                if (!v.isFinite() || v < -MAX_COVER_CSS || v > MAX_COVER_CSS || (k >= 2 && v < 0)) return null
                out[k] = v.toFloat()
            }
            return out
        }

        /** The farthest a page's card box may be said to reach, CSS px: past any screen. */
        private const val MAX_COVER_CSS = 100_000.0

        /**
         * The bridge line that gives the page what earlier cards spill onto the island ([IslandSpill]): [bitmap], the
         * part of the island at ([x], [y]) device px from its top left corner, as a PNG, its place and size in CSS px. The
         * page paints it over its backdrop and under its card (`#vitro-spill`), as HA paints an earlier card's spill under
         * a later card. Built as bytes, not as a [JSONObject]: base64 needs no JSON escape, so the PNG's text is written
         * once, not copied through a string, its escaped form and its UTF-8. Any thread (the spill's encoder).
         */
        internal fun spillLine(bitmap: android.graphics.Bitmap, x: Int, y: Int, dp: Float): VitroIslandServer.Line {
            val png = Bytes(bitmap.width * bitmap.height / 4 + 1024)
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) { "PNG encode failed" }
            val b64 = android.util.Base64.encode(png.buffer, 0, png.size(), android.util.Base64.NO_WRAP)
            fun css(v: Int) = Math.round(v / dp * 1000.0) / 1000.0
            val head = ("{\"type\":\"spill\",\"x\":${css(x)},\"y\":${css(y)},\"w\":${css(bitmap.width)},\"h\":${css(bitmap.height)}," +
                "\"url\":\"data:image/png;base64,").toByteArray(Charsets.US_ASCII)
            val tail = "\"}\n".toByteArray(Charsets.US_ASCII)
            val line = ByteArray(head.size + b64.size + tail.size)
            System.arraycopy(head, 0, line, 0, head.size)
            System.arraycopy(b64, 0, line, head.size, b64.size)
            System.arraycopy(tail, 0, line, head.size + b64.size, tail.size)
            return VitroIslandServer.Line("spill", line, coalesce = true)
        }

        /** The page has no spill: it clears its layer. It takes a spill's place in the bridge's queue ([spillLine]). */
        internal val NO_SPILL = VitroIslandServer.Line("spill", "{\"type\":\"spill\",\"url\":null}\n".toByteArray(Charsets.US_ASCII), coalesce = true)

        /** A byte stream whose buffer is read in place (the PNG goes into base64 without a copy). */
        private class Bytes(size: Int) : java.io.ByteArrayOutputStream(size) {
            val buffer: ByteArray get() = buf
        }

        /**
         * The bridge message that places the island on a view background its page paints ([themeCss]): the island's
         * offset ([dx], [dy] device px from the view's top left corner) and the view's size ([w] x [h]), in CSS px.
         */
        internal fun placeMessage(dx: Int, dy: Int, w: Int, h: Int, dp: Float): JSONObject {
            fun css(v: Int) = Math.round(v / dp * 100.0) / 100.0
            return JSONObject().put("type", "backdrop").put("x", -css(dx)).put("y", -css(dy)).put("w", css(w)).put("h", css(h))
        }

        /**
         * What lies under an island under the [fills] of the cards round it (nearest first): composited onto the first
         * opaque one, else onto the view's color, or kept as layers over the view's own background when the view isn't
         * one color.
         */
        internal fun backdropOf(ctx: VitroCardContext, fills: List<Int>): Backdrop {
            val opaque = fills.indexOfFirst { android.graphics.Color.alpha(it) == 0xFF }
            val above = (if (opaque >= 0) fills.subList(0, opaque) else fills).filter { android.graphics.Color.alpha(it) > 0 }
            val base = if (opaque >= 0) fills[opaque] else viewBackdrop(ctx) ?: return Backdrop(null, above)
            return Backdrop(above.asReversed().fold(base) { under, f -> over(f, under) }, emptyList())
        }

        /** The view's background when it is one opaque color, which an inline island paints under its card; else null. */
        internal fun viewBackdrop(ctx: VitroCardContext): Int? =
            (ctx.theme.background as? dev.glassworks.engine.vitro.theme.ThemeBackground.Solid)?.color?.takeIf { (it ushr 24) == 0xFF }

        /** [top] drawn over the opaque [under], as the browser composites a translucent fill. */
        internal fun over(top: Int, under: Int): Int {
            val a = android.graphics.Color.alpha(top) / 255f
            fun mix(t: Int, u: Int) = Math.round(t * a + u * (1 - a)).coerceIn(0, 255)
            return android.graphics.Color.rgb(
                mix(android.graphics.Color.red(top), android.graphics.Color.red(under)),
                mix(android.graphics.Color.green(top), android.graphics.Color.green(under)),
                mix(android.graphics.Color.blue(top), android.graphics.Color.blue(under)),
            )
        }

        /** The bridge message that replaces an island's `hass.entities`, `devices`, `areas` and `floors`. */
        internal fun registriesMessage(set: JSONObject): JSONObject =
            JSONObject().put("type", "registries").put("registries", set)

        private const val AXIS_NONE = 0
        private const val AXIS_HORIZONTAL = 1
        private const val AXIS_VERTICAL = 2
        private val VALID_BASE64 = Regex("""^[A-Za-z0-9+/=\s]+$""")

        /** Decodes a `data:` URI inline Lovelace JS resource into raw module source, or null for normal URLs. */
        /** `</script` in any case ends an HTML script element: an inline module escapes it as `<\/script`. */
        private val SCRIPT_END = Regex("</(script)", RegexOption.IGNORE_CASE)

        fun decodeInlineModule(url: String): String? {
            if (!url.startsWith("data:", ignoreCase = true)) return null
            val comma = url.indexOf(',')
            if (comma < 0) return null
            val meta = url.substring(5, comma).lowercase()
            val payload = url.substring(comma + 1)
            return runCatching {
                if (";base64" in meta) {
                    if (payload.isBlank() || !VALID_BASE64.matches(payload)) return null
                    String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
                } else {
                    // Percent-decoding only: a literal `+` in a data: URI is a plus, not a space.
                    java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
                }
            }.getOrNull()
        }

        /** A double-quoted HTML attribute value. `JSONObject.quote` would escape `/` as `\/` and break `/local/…` URLs. */
        internal fun htmlAttr(s: String): String =
            "\"" + s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;") + "\""

        /**
         * Builds the ~5 KB self-contained Lovelace card Micro-Host HTML for [config].
         * Runs inside GeckoView over [VitroIslandServer] with zero HA SPA overhead.
         */
        /**
         * `hass.user` for an island: the signed-in HA user's `id`, `name`, `is_admin` and `is_owner` (nothing else,
         * so no credentials reach card code), or null while `auth/current_user` hasn't answered, which leaves the
         * island on its anonymous `{ id: 'vitro', name: 'Panel' }` user.
         */
        fun islandUser(user: JSONObject): JSONObject? {
            val id = user.optString("id", "")
            if (id.isEmpty()) return null
            return JSONObject()
                .put("id", id)
                .put("name", user.optString("name", "").ifEmpty { "Panel" })
                .put("is_admin", user.optBoolean("is_admin", false))
                .put("is_owner", user.optBoolean("is_owner", false))
        }

        /**
         * Starts an island's `localStorage` from Home Assistant's (#881). Islands share one loopback origin, which
         * keeps its storage across app starts; [seed] is what HA's web UI holds on this panel ([VitroCardContext.pageStorage]).
         * A key HA's copy changed since the island last took it is taken again, and one HA dropped is dropped unless the
         * island changed it since; whatever else the island holds stays. What the island took last is kept under
         * [STORAGE_BASE_KEY] with HA's origin: for another Home Assistant, its copy wins every key it has, and what the
         * earlier one put in and the island never changed goes.
         *
         * The record is written before any value, so a value HA's copy put in is never there without it: when the
         * record doesn't fit, the island stays as it was and the next start tries again. A value that doesn't fit keeps
         * what the record said before, so it is tried again too; if that record can't be written, the record is kept
         * without the keys that failed (they are taken again next time), and only if even that fails does it go.
         */
        internal const val ISLAND_STORAGE_JS = """
function vitroSeedStorage(store, origin, seed) {
  if (!seed || typeof seed !== 'object') return 0;
  const BASE = '__vitro_ha_storage';
  const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
  // What the island took last, from whichever HA (owned), and from this one only (base).
  let owned = {};
  let sameOrigin = false;
  try {
    const b = JSON.parse(store.getItem(BASE) || 'null');
    if (b && b.items && typeof b.items === 'object') { owned = b.items; sameOrigin = b.origin === origin; }
  } catch (e) {}
  const base = sameOrigin ? owned : {};
  const planned = {};
  const writes = [];
  for (const k of Object.keys(seed)) {
    const v = seed[k];
    if (k === BASE || typeof v !== 'string') continue;
    planned[k] = v;
    if (base[k] !== v && store.getItem(k) !== v) writes.push(k);
  }
  // Dropped by HA (or put in by another HA) and unchanged by the island since: it goes.
  const removals = Object.keys(owned).filter((k) => k !== BASE && !own(planned, k) && store.getItem(k) === owned[k]);
  const record = (items) => JSON.stringify({ origin: origin, items: items });
  try { store.setItem(BASE, record(planned)); } catch (e) { return 0; }
  let changed = 0;
  const failed = [];
  for (const k of writes) { try { store.setItem(k, planned[k]); changed++; } catch (e) { failed.push(k); } }
  for (const k of removals) { try { store.removeItem(k); changed++; } catch (e) { failed.push(k); } }
  if (failed.length) {
    // The value the island still holds for a key it couldn't change is the one it took before (or none).
    const took = Object.assign({}, planned);
    for (const k of failed) { if (own(owned, k)) took[k] = owned[k]; else delete took[k]; }
    try { store.setItem(BASE, record(took)); } catch (e) {
      // No room for that one: the record written above, less the keys that failed (shorter, so it fits). A failed
      // key is then taken from HA's copy again at the next start, and what the island changed elsewhere stays its own.
      const kept = Object.assign({}, planned);
      for (const k of failed) delete kept[k];
      try { store.setItem(BASE, record(kept)); } catch (e2) { try { store.removeItem(BASE); } catch (e3) {} }
    }
  }
  return changed;
}
"""

        /** The `localStorage` key under which an island keeps what it last took from HA's copy ([ISLAND_STORAGE_JS]). */
        internal const val STORAGE_BASE_KEY = "__vitro_ha_storage"

        /**
         * The island's first script: [ISLAND_STORAGE_JS] with HA's copy, before any card script runs. Nothing when the
         * panel has no copy for this Home Assistant (the island's own storage stays as it is).
         */
        internal fun storageSeedScript(ctx: VitroCardContext): String {
            val seed = runCatching { ctx.pageStorage() }.getOrNull() ?: return ""
            // `<` escaped: a value can't end the script element or open an HTML comment in it.
            val seedJson = seed.toString().replace("<", "\\u003c")
            val originJson = JSONObject.quote(ctx.haBase).replace("<", "\\u003c")
            return "<script>\n$ISLAND_STORAGE_JS\ntry { vitroSeedStorage(window.localStorage, $originJson, $seedJson); } catch (e) {}\n</script>"
        }

        /**
         * An island's page is as wide and tall as its card, and HA's page is the dashboard's window, so a viewport media
         * query a card holds answers differently in each: Bubble Card 3.4.3's media player hides its volume button
         * under `@media screen and (max-width: 160px)`, its next button under 206 px and its previous one under 250 px.
         * In a 150 px card on a 720 px dashboard HA shows them all, and the island showed only play, its name in their
         * place (device parity run, s-bubble-card_type-media-player at w150). [ISLAND_VIEWPORT_JS] has every viewport
         * width and height query in the page (its style sheets, in every shadow root, and `matchMedia`) answer for the
         * dashboard's window, [hostViewportScript]'s [widthCss] by [heightCss] CSS px, as HA's page answers it.
         *
         * Each `(min-width: …)`, `(max-width: …)`, `(width: …)` and its range forms (`(width <= 250px)`) in px, em or
         * rem (em at the browser's 16 px, as a media query reads it) becomes a feature that is always true or always
         * false, so the rest of the query (`screen and`, `not`, `,`) still decides. A sheet's rules, its own media (a
         * `<link media>` or `<style media>`) and an `@import`'s are rewritten once each per window size, when the sheet is
         * made (`replaceSync`, `replace`), a rule goes in (`insertRule`: only that rule) or a `<style>` or `<link>` comes
         * into the page or a shadow root (a scan of the sheets not yet done, queued on one animation frame, and only
         * when a mutation added or changed a style or link: a page that redraws its text scans nothing). A list keeps
         * the text the page gave it, so a new window size ([viewportMessage], `__vitroViewportResize`) rewrites it
         * again, and `matchMedia(q).media` says `q`; a `MediaQueryList` the new size flips fires `change`. Other
         * features (orientation, hover, prefers-color-scheme) are left as they are.
         *
         * Viewport lengths go the same way: a `6vw` in a rule's declarations is 6% of the island's own width in its page
         * and 6% of the dashboard's window in HA's, so a census title card sized `clamp(30px, 6vw, 44px)` by its card_mod
         * drew at 30 px in a 498 px island where HA draws it at 44 (x-census-mushroom-title-cardmod-subtitle). Every
         * `vw`, `vh`, `vi`, `vb`, `vmin` and `vmax` (and their `s`, `l` and `d` forms) in a style rule, and in a media
         * query's length, becomes CSS px of the dashboard's window, on the same passes as the media lists: the rule's
         * text as the page gave it is kept, so a new window size rewrites it again. A rule with none is read once.
         * Inline styles (an element's `style` attribute) are left as they are.
         */
        internal const val ISLAND_VIEWPORT_JS = """
function vitroHostViewport(win, width, height) {
  const YES = '(min-width: 0px)';
  const NO = '(min-width: 100000000px)';
  // A viewport length's base in CSS px: vw and vi on the window's width, vh and vb on its height, and their small,
  // large and dynamic forms alike (a panel's window has no browser bars to come and go).
  const vpBase = (unit) => {
    const u = unit.toLowerCase().replace(/^[sld](?=v)/, '');
    return u === 'vw' || u === 'vi' ? width : u === 'vh' || u === 'vb' ? height
      : u === 'vmin' ? Math.min(width, height) : u === 'vmax' ? Math.max(width, height) : null;
  };
  const px = (n, unit) => {
    const v = parseFloat(n);
    if (!isFinite(v)) return null;
    const u = (unit || '').toLowerCase();
    if (u === 'px' || (u === '' && v === 0)) return v;
    if (u === 'em' || u === 'rem') return v * 16;
    const base = u ? vpBase(u) : null;
    if (base !== null) return v * base / 100;
    return null;
  };
  const size = (dim) => (dim.toLowerCase() === 'width' ? width : height);
  const cmp = (a, op, b) => op === '<' ? a < b : op === '<=' ? a <= b : op === '>' ? a > b : op === '>=' ? a >= b : a === b;
  const flip = { '<': '>', '<=': '>=', '>': '<', '>=': '<=', '=': '=' };
  const LEN = '(-?[0-9.]+)(px|em|rem|[sld]?v(?:w|h|i|b|min|max))?';
  // A declaration's viewport lengths (`clamp(30px, 6vw, 44px)`, `calc(100dvh - 56px)`, `--gap: 2vmin`) in CSS px of
  // the dashboard's window, as HA's page resolves them: the island's own viewport is only its card. Text in quotes
  // and in url() is left as it is, and so is a name that only ends in one (`--x6vw`).
  const HAS_VP = /\d[sld]?v(?:w|h|i|b|min|max)/i;
  const VP = /("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|url\([^)]*\))|(?<![\w.#-])([+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?)([sld]?v(?:w|h|i|b|min|max))(?![\w-])/gi;
  const lengths = (text) => {
    if (typeof text !== 'string' || !HAS_VP.test(text)) return text;
    return text.replace(VP, (m, kept, n, unit) => {
      if (kept) return kept;
      const v = px(n, unit);
      return v === null ? m : String(Math.round(v * 10000) / 10000) + 'px';
    });
  };
  const fix = (text) => {
    if (typeof text !== 'string' || !/(width|height)/i.test(text)) return text;
    return text
      // (min-width: 600px), (max-height: 30em), (width: 0)
      .replace(new RegExp('\\(\\s*(min-|max-)?(width|height)\\s*:\\s*' + LEN + '\\s*\\)', 'gi'), (m, mm, dim, n, unit) => {
        const v = px(n, unit);
        if (v === null) return m;
        const at = size(dim);
        const ok = !mm ? at === v : mm.toLowerCase() === 'min-' ? at >= v : at <= v;
        return ok ? YES : NO;
      })
      // (width <= 250px), (width > 30em)
      .replace(new RegExp('\\(\\s*(width|height)\\s*(<=|>=|<|>|=)\\s*' + LEN + '\\s*\\)', 'gi'), (m, dim, op, n, unit) => {
        const v = px(n, unit);
        return v === null ? m : cmp(size(dim), op, v) ? YES : NO;
      })
      // (250px >= width)
      .replace(new RegExp('\\(\\s*' + LEN + '\\s*(<=|>=|<|>|=)\\s*(width|height)\\s*\\)', 'gi'), (m, n, unit, op, dim) => {
        const v = px(n, unit);
        return v === null ? m : cmp(size(dim), flip[op], v) ? YES : NO;
      })
      // (100px < width <= 250px)
      .replace(new RegExp('\\(\\s*' + LEN + '\\s*(<=|<|>=|>)\\s*(width|height)\\s*(<=|<|>=|>)\\s*' + LEN + '\\s*\\)', 'gi'), (m, n1, u1, op1, dim, op2, n2, u2) => {
        const a = px(n1, u1), b = px(n2, u2);
        if (a === null || b === null) return m;
        const at = size(dim);
        return cmp(at, flip[op1], a) && cmp(at, op2, b) ? YES : NO;
      });
  };
  // Each media list (a rule's, a sheet's) is rewritten from the text it first had, so a new window size rewrites it
  // again from the page's own words. The sheets known to be done at this size ([gen]) are skipped by a scan.
  const original = new WeakMap();
  const sheetGen = new WeakMap();
  let gen = 0;
  const retext = (owner) => {
    const list = owner.media;
    if (!list) return;
    let o = original.get(owner);
    if (o === undefined) { o = list.mediaText; original.set(owner, o); }
    const f = fix(o);
    if (f !== list.mediaText) list.mediaText = f;
  };
  // Each rule's declarations, rewritten from the text they first had; a rule with no viewport length is noted once
  // and never read again.
  const declared = new WeakMap();
  const relength = (r) => {
    const st = r.style;
    if (!st) return;
    let o = declared.get(r);
    if (o === null) return;
    if (o === undefined) {
      o = st.cssText;
      if (!HAS_VP.test(o || '')) { declared.set(r, null); return; }
      declared.set(r, o);
    }
    const f = lengths(o);
    if (f !== st.cssText) st.cssText = f;
  };
  const fixRule = (r) => {
    try { retext(r); } catch (e) {}
    try { relength(r); } catch (e) {}
    const kids = r.cssRules;
    if (kids) for (let i = 0; i < kids.length; i++) fixRule(kids[i]);
    const imported = r.styleSheet;
    if (imported) fixSheet(imported);
  };
  const fixSheet = (sheet) => {
    if (!sheet) return;
    sheetGen.set(sheet, gen);
    try { retext(sheet); } catch (e) {}
    try {
      const rules = sheet.cssRules;
      if (rules) for (let i = 0; i < rules.length; i++) fixRule(rules[i]);
    } catch (e) { /* another origin's sheet */ }
  };
  const seenLinks = new WeakSet();
  // Only the sheets this size hasn't done: a `<style>` whose text changed is a new sheet, a link's comes on its load.
  const scan = (root) => {
    try {
      for (const s of root.styleSheets || []) if (sheetGen.get(s) !== gen) fixSheet(s);
      for (const s of root.adoptedStyleSheets || []) if (sheetGen.get(s) !== gen) fixSheet(s);
      for (const l of root.querySelectorAll ? root.querySelectorAll('link[rel~="stylesheet"]') : []) {
        if (!seenLinks.has(l)) { seenLinks.add(l); l.addEventListener('load', () => fixSheet(l.sheet)); }
      }
    } catch (e) {}
  };
  const P = win.CSSStyleSheet && win.CSSStyleSheet.prototype;
  if (P) {
    const replaceSync = P.replaceSync;
    if (replaceSync) P.replaceSync = function (t) { const r = replaceSync.call(this, t); fixSheet(this); return r; };
    const replace = P.replace;
    if (replace) P.replace = function (t) { return replace.call(this, t).then((s) => { fixSheet(this); return s; }); };
    // Only the rule that went in: CSS-in-JS inserts thousands, one at a time.
    const insertRule = P.insertRule;
    if (insertRule) P.insertRule = function (rule, i) {
      const at = insertRule.apply(this, arguments);
      try { const r = this.cssRules[at]; if (r) fixRule(r); } catch (e) {}
      return at;
    };
  }
  const G = win.CSSGroupingRule && win.CSSGroupingRule.prototype;
  if (G && G.insertRule) {
    const insertRule = G.insertRule;
    G.insertRule = function (rule, i) {
      const at = insertRule.apply(this, arguments);
      try { const r = this.cssRules[at]; if (r) fixRule(r); } catch (e) {}
      return at;
    };
  }
  // The roots the page has (the document and every shadow root), to scan again when the window changes size.
  const Ref = win.WeakRef || (typeof WeakRef !== 'undefined' ? WeakRef : null);
  const roots = [];
  const holdsSheet = (n) => n && n.nodeType === 1 && (n.nodeName === 'STYLE' || n.nodeName === 'LINK' || (n.querySelector ? !!n.querySelector('style, link') : false));
  const raf = win.requestAnimationFrame ? (f) => win.requestAnimationFrame(f) : (f) => setTimeout(f, 16);
  const dirty = new Set();
  let queued = false;
  const flush = () => { queued = false; const todo = Array.from(dirty); dirty.clear(); for (const root of todo) scan(root); };
  const later = (root) => { dirty.add(root); if (!queued) { queued = true; raf(flush); } };
  // A mutation only matters when a style or link came in, a `<style>`'s text changed, or its media attribute did: a
  // page that draws text 100 times scans nothing.
  const changed = (records) => {
    let hit = false;
    for (const rec of records) {
      if (rec.type === 'childList') {
        const t = rec.target;
        if (t && t.nodeName === 'STYLE') hit = true;
        else for (const n of rec.addedNodes) if (holdsSheet(n)) { hit = true; break; }
      } else if (rec.type === 'characterData') {
        const p = rec.target && rec.target.parentNode;
        if (p && p.nodeName === 'STYLE') hit = true;
      } else if (rec.type === 'attributes') {
        const t = rec.target;
        if (t && (t.nodeName === 'STYLE' || t.nodeName === 'LINK')) {
          // The media attribute changed: the sheet's list is the page's words again.
          const s = t.sheet;
          if (s) { original.delete(s); sheetGen.delete(s); }
          hit = true;
        }
      }
      if (hit) return true;
    }
    return hit;
  };
  const watch = (root) => {
    roots.push(Ref ? new Ref(root) : { deref: () => root });
    scan(root);
    try {
      new win.MutationObserver((records) => { if (changed(records)) later(root); })
        .observe(root, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['media'] });
    } catch (e) {}
  };
  const E = win.Element && win.Element.prototype;
  if (E && E.attachShadow) {
    const attach = E.attachShadow;
    E.attachShadow = function () { const root = attach.apply(this, arguments); watch(root); return root; };
  }
  if (win.document) watch(win.document);
  // matchMedia answers for the dashboard's window too, and says the text it was asked. A list a size change flips
  // fires `change`, as a resized window's would.
  const lists = [];
  const entries = new WeakMap();
  const mm = win.matchMedia;
  if (mm) win.matchMedia = function (q) {
    const f = fix(q);
    const list = mm.call(win, f);
    if (typeof q === 'string' && f !== q) {
      try {
        Object.defineProperty(list, 'media', { configurable: true, get: () => q });
        entries.set(list, { q, f, matches: list.matches, live: list });
        lists.push(Ref ? new Ref(list) : { deref: () => list });
      } catch (e) {}
    }
    return list;
  };
  const announce = (list, matches, q) => {
    try {
      const Ev = win.MediaQueryListEvent;
      const ev = typeof Ev === 'function' ? new Ev('change', { media: q, matches }) : Object.assign(new win.Event('change'), { media: q, matches });
      list.dispatchEvent(ev);
    } catch (e) {}
  };
  // The window is now w x h: every rule's list again from its own words, and the lists the answer flipped for.
  const resize = (w, h) => {
    if (!(w > 0) || !(h > 0) || (w === width && h === height)) return;
    width = w; height = h; gen++;
    for (let i = roots.length - 1; i >= 0; i--) {
      const root = roots[i].deref();
      if (root) scan(root); else roots.splice(i, 1);
    }
    let kept = 0;
    for (let i = 0; i < lists.length; i++) {
      const ref = lists[i];
      const list = ref.deref();
      const entry = list && entries.get(list);
      if (!entry) continue;
      lists[kept++] = ref;
      const f = fix(entry.q);
      if (f === entry.f) continue;
      entry.f = f;
      const now = mm.call(win, f);
      const was = entry.matches;
      entry.live = now;
      entry.matches = now.matches;
      try { Object.defineProperty(list, 'matches', { configurable: true, get: () => entry.live.matches }); } catch (e) {}
      if (now.matches !== was) announce(list, now.matches, entry.q);
    }
    lists.length = kept;
  };
  win.__vitroViewportResize = resize;
  fix.resize = resize;
  fix.lengths = lengths;
  return fix;
}
"""

        /** The dashboard's window as the island's page is told it (`viewport`): CSS px, as [hostViewportScript] bakes in. */
        internal fun viewportMessage(widthCss: Float, heightCss: Float): JSONObject =
            JSONObject().put("type", "viewport").put("width", Math.round(widthCss * 1000.0) / 1000.0).put("height", Math.round(heightCss * 1000.0) / 1000.0)

        /** The island's script that runs [ISLAND_VIEWPORT_JS] for the dashboard's window, before any other. */
        internal fun hostViewportScript(widthCss: Float, heightCss: Float): String =
            "<script>\n$ISLAND_VIEWPORT_JS\ntry { vitroHostViewport(window, ${cssNumber(widthCss)}, ${cssNumber(heightCss)}); } catch (e) {}\n</script>"

        private fun cssNumber(v: Float): String = if (v.isFinite() && v > 0f) "%.3f".format(java.util.Locale.ROOT, v) else "0"

        /**
         * The island page's wall clock held at [VitroClock]'s instant, while the device parity run holds it
         * ([VitroClock.freeze]; nothing in an app does, so an app's island never gets this script). HA's page holds its
         * `Date` at the same instant through the run's extension (parity-extension's `holdClock`), and Vitro's own cards
         * read [VitroClock]: the island's card (a relative time, a clock) prints the same text on every draw too.
         *
         * Written into the page rather than asked for: the extension used to ask the fake for the instant with a
         * synchronous request at the island page's start, through the island server. The island pages of a screen had
         * already asked that server for every card script they preload, and the request reached it only after all of
         * them (about 100), so every island page stood still at its first line for seconds (CI's `b120`: the page's
         * bridge connected 2.4 s later than on `exp/vitro`, "all pages done" at 2743 ms instead of 251 ms; 5172 and
         * 9997 ms instead of 293 and 245 on 12-island screens). Here the page has the instant before its first script
         * with no request at all.
         *
         * As the extension's clock: each read 1 ms after the one before, up to 999 ms past the instant, so two reads of
         * "now" never fall on the same millisecond (a chart's window start and its axis) and the second never changes.
         * A timer's tick (a `setInterval` callback) reads the instant plus [VitroClock.HELD_TICK_MS] and counts no read,
         * as on HA's page and in Vitro's own cards: a playing media player redraws its position every second on one. HA's
         * page, which reads the clock about ten times a second, had crept on where this page hadn't (mini-media-player's
         * bar 1 to 2 device px further at 498 px, and a pixel more every half minute, #1297); now every side draws the
         * same position on every tick. Only the wall clock: `new Date(x)`, `Date.parse`, `Date.UTC`,
         * `performance.now()`, timers and animations are the real ones.
         */
        internal const val ISLAND_HELD_CLOCK_JS = """
function vitroHoldClock(win, at) {
  if (!(typeof at === 'number' && at > 0 && isFinite(at))) return;
  const RealDate = win.Date;
  let reads = 0;
  // A timer's tick reads the end of the instant's second and counts no read.
  let ticking = 0;
  const read = () => (ticking ? at + 999 : at + (reads < 999 ? reads++ : 999));
  const RealSetInterval = win.setInterval;
  if (typeof RealSetInterval === 'function') {
    win.setInterval = function setInterval(fn, ...rest) {
      if (typeof fn !== 'function') return RealSetInterval.call(this, fn, ...rest);
      return RealSetInterval.call(this, function (...a) {
        ticking++;
        try { return fn.apply(this, a); } finally { ticking--; }
      }, ...rest);
    };
  }
  // Date() without new returns a string of the time now, as the real one does.
  function HeldDate(...args) {
    if (!new.target) return new RealDate(read()).toString();
    return Reflect.construct(RealDate, args.length ? args : [read()], new.target);
  }
  HeldDate.prototype = RealDate.prototype;
  HeldDate.now = read;
  HeldDate.parse = RealDate.parse;
  HeldDate.UTC = RealDate.UTC;
  Object.defineProperty(HeldDate, 'name', { value: 'Date' });
  win.Date = HeldDate;
}
"""

        /**
         * [ISLAND_HELD_CLOCK_JS] at [VitroClock]'s held instant ([VitroClock.instant]: where HA's page starts its clock,
         * not where Vitro's own cards read it), the page's first script; nothing while the clock runs.
         */
        internal fun heldClockScript(): String {
            if (!VitroClock.isFrozen) return ""
            return "<script>\n$ISLAND_HELD_CLOCK_JS\ntry { vitroHoldClock(window, ${VitroClock.instant()}); } catch (e) {}\n</script>"
        }

        /**
         * The island page's Inter: the variable Inter 4.001 Vitro bundles (core's `res/font/inter.ttf`), from the island
         * server ([VitroIslandServer.FONT_PREFIX]). Vitro draws its own cards in it when a theme names it (the Vitro Glass
         * theme's body font is "Google Sans", "Product Sans", Inter), and Android has no Inter of its own, so an island
         * page without it took the next family of the list, Android's Roboto: a Mushroom lock card's "Front Door Lock"
         * was 100.7 CSS px wide in the island and 108.3 in HA's page (which the parity run gives the same file), and a
         * layout-card's tile next to it sat 7 px left (#1349, #1406, #1404, #1409). Declared as the run's extension
         * declares it on HA's page (`new FontFace('Inter', url, { weight: '100 900' })`): every weight, normal style, and
         * Gecko's automatic optical size. A page whose font list doesn't name Inter never loads it.
         */
        internal const val INTER_FONT_FACE =
            "@font-face { font-family: \"Inter\"; src: url(\"/__vitro/font/inter.ttf\") format(\"truetype\"); font-weight: 100 900; font-style: normal; }"

        /**
         * The config an island hands its card: [raw], except for what the card reads from HA's page that an island
         * has no part of. Bubble Card 3.4.3 (`setLayout`) takes `card_layout`, else `large` when HA's page shows a view
         * other than masonry (it looks for `hui-sections-view` and the other views under `hui-root`), else `normal`; and
         * in such a view it drops a `normal` set on a card with bottom sub-buttons. An island has no `hui-root`, so each
         * Bubble card in it, however deep, gets the layout Bubble picks in [viewType] written in (null: outside a view,
         * as Bubble outside HA's page). Tablet Vitro run 3: a slider in a sections view was 52 px in its island, 56 in HA.
         */
        internal fun islandConfig(raw: JSONObject, viewType: String?): JSONObject {
            if (viewType == null || viewType == "masonry" || !raw.toString().contains(BUBBLE_TYPE)) return raw
            fun bottomSubButtons(card: JSONObject): Boolean {
                val sub = card.optJSONObject("sub_button") ?: return false
                val bottom = sub.optJSONArray("bottom") ?: return false
                return (0 until bottom.length()).any { bottom.opt(it).let { b -> b != null && b != JSONObject.NULL && b != false && b != "" && b != 0 } }
            }
            fun walk(v: Any?): Any? = when (v) {
                is JSONObject -> JSONObject().also { out ->
                    for (k in v.keys()) out.put(k, walk(v.get(k)))
                    if (out.optString("type") == BUBBLE_TYPE) {
                        val layout = out.opt("card_layout")
                        if (layout == null || layout == JSONObject.NULL || (layout == "normal" && bottomSubButtons(out))) out.put("card_layout", "large")
                    }
                }
                is org.json.JSONArray -> org.json.JSONArray().also { out -> for (i in 0 until v.length()) out.put(walk(v.get(i))) }
                else -> v
            }
            return walk(raw) as JSONObject
        }

        private const val BUBBLE_TYPE = "custom:bubble-card"

        /**
         * The address the island page loads a Lovelace resource from: one on Home Assistant (a path, `/local/card.js`)
         * under the island server's capability [base], so the browser holds the card at an address that has it and the
         * card's own imports carry it too. A resource on another site, or HA's own full URL, is as written.
         */
        internal fun resourceUrl(url: String, base: String): String =
            if (url.startsWith("/") && !url.startsWith("//")) base + url else url

        /**
         * The island page for [config]. [base]: the island server's capability (`VitroIslandServer.capPath`), which
         * every address the page builds for the server's proxy and bridge starts with ("" in tests without a server).
         */
        internal fun buildIslandHtml(
            ctx: VitroCardContext,
            config: CardConfig,
            fillViewport: Boolean = false,
            slotId: String = "s0",
            base: String = "",
            inherited: Map<String, String> = emptyMap(),
            grid: IslandGrid? = null,
            /** What the page paints under its card ([themeCss]), as the theme message will: the island's own. */
            backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
        ): String {
            val tag = config.type.removePrefix("custom:")
            val themeCss = themeCss(ctx, fillViewport, inherited, backdrop)
            val resourceScripts = ctx.resources.joinToString("\n") { r ->
                val inlineJs = decodeInlineModule(r.url)
                val src = resourceUrl(r.url, base)
                when {
                    inlineJs != null -> "<script type=\"module\">\n${inlineJs.replace(SCRIPT_END, "<\\\\/$1")}\n</script>"
                    r.type == "css" -> """<link rel="stylesheet" href=${htmlAttr(src)}>"""
                    r.type == "module" -> """<script type="module" src=${htmlAttr(src)}></script>"""
                    else -> """<script src=${htmlAttr(src)}></script>"""
                }
            }
            // `/` as it is (JSONObject.quote writes `\/`): the page's own addresses read plainly.
            val baseJson = JSONObject.quote(base).replace("\\/", "/").replace("<", "\\u003c")
            val cfgJson = islandConfig(config.raw, ctx.viewType).toString()
            val haCfgJson = ctx.haConfig().toString()
            val haUserJson = islandUser(ctx.haUser())?.toString() ?: "null"
            // The user's language and formats, as HA's page holds them in `hass.locale` (HaLocale).
            // One read of the locale: its formats and its language (lang, dir) agree.
            val locale = HaLocale.current
            val haLocaleJson = locale.toJson().toString()
            val tokenJson = JSONObject.quote(ctx.accessToken().orEmpty())
            val language = locale.language
            // HA's translationMetadata for the user's language: a right-to-left one lays the page out that way too.
            val langMeta = languageMeta(language)
            val stringsJson = JSONObject.quote(IslandStrings.path())
            val panelJson = JSONObject.quote(panelUrlOf(ctx.pageUrl()))
            val heightRule = if (fillViewport) "height: 100vh; width: 100vw;" else ""
            return """
<!DOCTYPE html>
<html lang=${htmlAttr(language)} dir=${htmlAttr(if (langMeta.optBoolean("isRTL")) "rtl" else "ltr")}${if (!fillViewport && grid?.heightCss != null) " class=\"vitro-slot-fixed\"" else ""}>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="same-origin">
${heldClockScript()}
${hostViewportScript(ctx.context.resources.displayMetrics.widthPixels / ctx.dp, ctx.context.resources.displayMetrics.heightPixels / ctx.dp)}
${storageSeedScript(ctx)}
<style id="vitro-theme">
$themeCss</style>
<style>
/* The island is the card's whole page, with no HA header above it: a card that takes var(--header-height) off the
   viewport's height fills it, as in HA's kiosk view (the header hidden, its height 0). */
:root { --header-height: 0px; }
/* HA's root font size (frontend 20261125.1, src/resources/theme/typography.globals.ts: `html { font-size: 14px }`),
   which its variables only copy (ha-root-vars.json holds no plain property), and its page's text-size-adjust
   (src/html/index.html.template). A card's `rem` and every em it inherits from the page are HA's 14 px, not the
   browser's 16: clock-weather-card's 4rem clock, mini-media-player's and bar-card's em rows drew 16/14 too big. */
html { font-size: 14px; -webkit-text-size-adjust: 100%; text-size-adjust: 100%; }
/* HA's Web Awesome tokens (src/resources/theme/wa.globals.ts, waMainStyles), which its Web Awesome elements read (the
   island's ha-slider and ha-icon-button): on html as HA sets them, so a theme's own values for them still win. */
html {
  --wa-focus-ring-style: solid; --wa-focus-ring-width: 2px; --wa-focus-ring-offset: 2px;
  --wa-focus-ring: var(--wa-focus-ring-style) var(--wa-focus-ring-width) var(--wa-focus-ring-color);
  --wa-space-xs: var(--ha-space-2); --wa-space-m: var(--ha-space-4); --wa-space-l: var(--ha-space-6); --wa-space-xl: var(--ha-space-8);
  --wa-font-weight-action: var(--ha-font-weight-medium); --wa-font-weight-body: var(--ha-font-weight-normal);
  --wa-transition-normal: var(--ha-animation-duration-fast); --wa-transition-fast: var(--ha-animation-duration-instant);
  --wa-transition-easing: ease;
  --wa-border-style: solid; --wa-border-width-s: var(--ha-border-width-sm); --wa-border-width-m: var(--ha-border-width-md);
  --wa-border-width-l: var(--ha-border-width-lg); --wa-border-radius-s: var(--ha-border-radius-sm);
  --wa-border-radius-m: var(--ha-border-radius-md); --wa-border-radius-l: var(--ha-border-radius-lg);
  --wa-border-radius-pill: var(--ha-border-radius-pill);
  --wa-line-height-condensed: var(--ha-line-height-condensed);
  --wa-font-size-s: var(--ha-font-size-s); --wa-font-size-m: var(--ha-font-size-m); --wa-font-size-l: var(--ha-font-size-l);
  --wa-shadow-s: var(--ha-box-shadow-s); --wa-shadow-m: var(--ha-box-shadow-m); --wa-shadow-l: var(--ha-box-shadow-l);
  --wa-form-control-padding-block: 0.75em; --wa-form-control-value-line-height: var(--wa-line-height-condensed);
  --wa-form-control-value-font-weight: var(--wa-font-weight-body); --wa-form-control-border-radius: var(--wa-border-radius-l);
  --wa-form-control-border-style: var(--wa-border-style); --wa-form-control-border-width: var(--wa-border-width-s);
  --wa-form-control-height: 40px; --wa-form-control-padding-inline: var(--ha-space-3);
}
/* What every card inherits in HA's dashboard: hui-root's haStyle :host (src/resources/styles.ts, haStyle; hui-root.ts
   styles), HA's body text at 14 px, its normal weight and its 1.6 line height. A card that sets none of its own takes
   them: Bubble Card's empty column (an empty inline-block) is one 22.4 px line in HA, and was the browser's normal
   line in an island. */
body { font-size: var(--ha-font-size-m, 14px); font-weight: var(--ha-font-weight-normal, 400); line-height: var(--ha-line-height-normal, 1.6); }
/* HA's page draws its text in the theme's body font (`--ha-font-family-body`, Roboto by default: Android's own sans),
   smoothed as HA smooths it, and Vitro's own cards take the same font ([VitroFonts]): so does the island. */
$INTER_FONT_FACE
html, body { margin: 0; padding: 0; background: transparent; color: var(--primary-text-color); font-family: var(--ha-font-family-body, var(--primary-font-family, Roboto, Noto, sans-serif)); -webkit-font-smoothing: var(--ha-font-smoothing, antialiased); -moz-osx-font-smoothing: var(--ha-moz-osx-font-smoothing, grayscale); overflow: hidden; $heightRule }
/* What earlier cards spill onto the island (IslandSpill, the bridge's `spill`): over the page's backdrop (the root's
   background, and the view's own under html::before, which comes first in the tree), under every other box of the
   page, as HA paints an earlier card's spill under a later card's ha-card and its content. */
#vitro-spill { position: fixed; left: 0; top: 0; width: 0; height: 0; z-index: -1; pointer-events: none; background: none no-repeat 0 0 / 100% 100%; }
/* A slot of a fixed height (grid_options.rows), which the card may run past (vitroOverflowBottom): body clips (its
   overflow: hidden) at its own height, which is #mount's, so it fills the viewport, which the panel makes as tall as the
   card runs. Across it is the viewport's width already. */
html.vitro-slot-fixed { height: 100%; }
html.vitro-slot-fixed body { min-height: 100%; }
#mount { width: 100%; ${if (fillViewport) "height: 100vh;" else grid?.heightCss?.let { "height: ${it}px;" } ?: ""}${grid?.let { gridSlotCss(it) } ?: ""} }
ha-card.vitro-fallback { padding: 12px 16px; }
.vitro-title { font-size: 1.15em; font-weight: 500; padding-bottom: 8px; }
.vitro-row { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 6px 0; }
.vitro-state { color: var(--secondary-text-color); }
</style>
<script>
// Minimal HA custom-element shims for GeckoView Micro-Islands (zero HA SPA).
// ha-card as HA's is (frontend 20261125.1, ha-card.ts): its look in its own shadow root (:host), so it holds wherever
// the card puts it, in the card's shadow root too, where a rule in this page never reaches (it used to have no
// background, corners or border there). HA's core tokens aren't in this page: their values are the fallbacks.
if (!customElements.get('ha-card')) {
  const HA_CARD_CSS = ':host{background:var(--ha-card-background,var(--card-background-color,white));' +
    'backdrop-filter:var(--ha-card-backdrop-filter,none);box-shadow:var(--ha-card-box-shadow,none);box-sizing:border-box;' +
    'border-radius:var(--ha-card-border-radius,var(--ha-border-radius-lg,12px));border-width:var(--ha-card-border-width,1px);' +
    'border-style:solid;border-color:var(--ha-card-border-color,var(--divider-color,#e0e0e0));color:var(--primary-text-color);' +
    'transition:all .3s ease-out;display:block;position:relative}' +
    ':host([raised]){box-shadow:var(--ha-card-box-shadow,0px 2px 1px -1px #0003, 0px 1px 1px 0px #00000024, 0px 1px 3px 0px #0000001f);border:none}' +
    '.card-header,:host ::slotted(.card-header){color:var(--ha-card-header-color,var(--primary-text-color));' +
    'font-family:var(--ha-card-header-font-family,inherit);font-size:var(--ha-card-header-font-size,var(--ha-font-size-2xl,24px));' +
    'letter-spacing:-.012em;line-height:var(--ha-line-height-condensed,1.2);' +
    'padding:var(--ha-space-5,20px) var(--ha-space-4,16px) var(--ha-space-6,24px);font-weight:var(--ha-font-weight-normal,400);' +
    'margin-block:0;display:block}' +
    ':host ::slotted(.card-content:not(:nth-child(1 of .card-content,.card-header))),slot:not(:first-child)::slotted(.card-content)' +
    '{margin-top:calc(var(--ha-space-2,8px) * -1);padding-top:0}' +
    ':host ::slotted(.card-content){padding:var(--ha-space-4,16px)}' +
    ':host ::slotted(.card-actions){border-top:1px solid var(--divider-color,#e8e8e8);padding:var(--ha-space-2,8px)}';
  customElements.define('ha-card', class extends HTMLElement {
    static get observedAttributes() { return ['header', 'raised']; }
    constructor() {
      super();
      // As HA's render: the h1 only with a header, then the slot. The style goes last: HA's rules read whether the
      // slot is the first child (`slot:not(:first-child)`), and Lit's styles are no child at all.
      const root = this.attachShadow({ mode: 'open' });
      root.innerHTML = '<slot></slot><style>' + HA_CARD_CSS + '</style>';
      this._h = null;
    }
    connectedCallback() {
      vitroUpgradeCard(this);
      // HA's ha-card is a LitElement, and card-mod applies a card's card_mod from its firstUpdated, which card-mod
      // patches onto ha-card's class (patch/ha-card.ts): Lit calls it once, in a microtask after the first connect,
      // once the card that holds it has its config. This element calls it the same way, so card-mod (a Lovelace
      // resource like any other) styles a card a custom card makes inside the island (a stack's) as it does in HA.
      // Without card-mod, there is none to call. Not the island's own card's ha-card: card-mod's patch returns at once
      // for a card whose host sits in a hui-card, as every dashboard card does on HA's page, and its hui-card patch
      // styles that card instead, from the card's own shadow root (vitroCardModHook). Styled from here, card-mod put its
      // <card-mod> in ha-card itself, after the card's own children: mini-graph-card's last block (`ha-card >
      // div:last-child { padding-bottom: 0 }`) kept 16 px of padding, and the island was 16 px taller than HA's card
      // (device parity run, x-census-mini-graph-card-thresholds-extrema-style).
      if (this._vitroFirstUpdated) return;
      this._vitroFirstUpdated = true;
      Promise.resolve().then(() => {
        if (typeof this.firstUpdated !== 'function') return;
        // card-mod's own test: the ha-card's parent is the card's shadow root (`this.parentNode.host`).
        const host = this.parentNode && this.parentNode.host;
        if (host && host.__vitroIslandCard) return;
        try { Promise.resolve(this.firstUpdated(new Map())).catch(() => {}); } catch (e) {}
      });
    }
    attributeChangedCallback(name, _old, v) { if (name === 'header') this.header = v; }
    // HA: the header, when set, as an h1 above the card's content; none without one.
    set header(v) {
      this._header = v || '';
      if (!this._header) { if (this._h) { this._h.remove(); this._h = null; } return; }
      if (!this._h) {
        this._h = document.createElement('h1');
        this._h.className = 'card-header';
        this.shadowRoot.insertBefore(this._h, this.shadowRoot.firstChild);
      }
      this._h.textContent = this._header;
    }
    get header() { return this._header || ''; }
    set raised(v) { if (v) this.setAttribute('raised', ''); else this.removeAttribute('raised'); }
    get raised() { return this.hasAttribute('raised'); }
  });
  // A property set before the element upgraded sits on the instance and hides the class accessor: move it over.
  function vitroUpgradeCard(el) {
    for (const p of ['header', 'raised']) {
      if (Object.prototype.hasOwnProperty.call(el, p)) { const v = el[p]; delete el[p]; el[p] = v; }
    }
  }
}
// Where card-mod (and the helpers thomasloven's cards share, auto-entities') find hass: HA's `home-assistant`, or
// `hc-main`, the element of HA's Cast receiver, which holds the same hass. card-mod styles nothing until one has a
// hass with its themes: without it, an island's card_mod never applied. The island stands in as `hc-main`, a hidden
// element whose hass is the card's: `home-assistant` stays undefined, as cards that look inside HA's own page (Bubble
// Card's view lookups) expect of an island. card-mod's templates then see `browser` as "CAST", as on a Cast screen.
if (!customElements.get('home-assistant') && !customElements.get('hc-main')) {
  customElements.define('hc-main', class extends HTMLElement {
    get hass() { return window.__vitroHass; }
    connectedCallback() { this.style.display = 'none'; }
  });
  const addMain = () => { if (!document.querySelector('hc-main')) document.body.appendChild(document.createElement('hc-main')); };
  if (document.body) addMain(); else document.addEventListener('DOMContentLoaded', addMain);
}
// HA's ha-svg-icon (frontend 20261125.1, src/components/ha-svg-icon.ts): its look on :host in its own shadow root, so
// a card's own rule for it wins as over HA's, and its `<svg><g><path class="primary-path">` there. A path set later
// goes into the same g, also once a card has moved that g into an svg of its own: modern-circular-gauge takes it out
// of ha-state-icon > ha-icon > ha-svg-icon's shadow roots and draws it in its gauge, and Lit keeps HA's path in it.
if (!customElements.get('ha-svg-icon')) {
  const SVG_ICON_CSS = ':host{display:var(--ha-icon-display,inline-flex);align-items:center;justify-content:center;' +
    'position:relative;vertical-align:middle;fill:var(--icon-primary-color,currentcolor);' +
    'width:var(--mdc-icon-size,24px);height:var(--mdc-icon-size,24px)}' +
    'svg{width:100%;height:100%;pointer-events:none;display:block}' +
    'path.primary-path{opacity:var(--icon-primary-opactity,1)}' +
    'path.secondary-path{fill:var(--icon-secondary-color,currentcolor);opacity:var(--icon-secondary-opactity,0.5)}';
  const SVG_NS = 'http://www.w3.org/2000/svg';
  customElements.define('ha-svg-icon', class extends HTMLElement {
    static get observedAttributes() { return ['path']; }
    constructor() {
      super();
      const root = this.attachShadow({ mode: 'open' });
      const svg = document.createElementNS(SVG_NS, 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('preserveAspectRatio', 'xMidYMid meet');
      svg.setAttribute('focusable', 'false');
      svg.setAttribute('role', 'img');
      svg.setAttribute('aria-hidden', 'true');
      this._g = document.createElementNS(SVG_NS, 'g');
      svg.appendChild(this._g);
      this._svg = svg;
      // The style goes last: Lit's styles are no child at all.
      const style = document.createElement('style');
      style.textContent = SVG_ICON_CSS;
      root.append(svg, style);
    }
    connectedCallback() { vitroUpgrade(this, ['path', 'secondaryPath', 'viewBox']); this._render(); }
    attributeChangedCallback() { this._render(); }
    // `path` is a property and an attribute, `secondaryPath` and `viewBox` properties only, as HA declares them.
    set path(v) { this._path = v; this._render(); }
    get path() { return this._path !== undefined ? this._path : (this.getAttribute('path') || undefined); }
    set secondaryPath(v) { this._secondary = v; this._render(); }
    get secondaryPath() { return this._secondary; }
    set viewBox(v) { this._viewBox = v; this._render(); }
    get viewBox() { return this._viewBox; }
    _render() {
      if (!this._svg) return;
      this._svg.setAttribute('viewBox', this.viewBox || '0 0 24 24');
      this._primary = this._part(this._primary, 'primary-path', this.path, null);
      this._secondaryEl = this._part(this._secondaryEl, 'secondary-path', this.secondaryPath, this._primary);
    }
    // One of the g's paths: there only while it has data, the secondary after the primary, as HA's template renders them.
    _part(el, cls, d, before) {
      if (!d) { if (el) el.remove(); return null; }
      if (!el) {
        el = document.createElementNS(SVG_NS, 'path');
        el.setAttribute('class', cls);
        if (before && before.parentNode === this._g) before.after(el);
        else if (cls === 'primary-path') this._g.insertBefore(el, this._g.firstChild);
        else this._g.appendChild(el);
      }
      el.setAttribute('d', d);
      return el;
    }
  });
}
if (!customElements.get('ha-icon')) {
  const iconPaths = new Map();
  // The MDI icon an `icon` names, as HA's ha-icon reads it (frontend 20261125.1, src/components/ha-icon.ts _loadIcon,
  // src/data/iconsets.ts MDI_PREFIXES): `prefix:name`, where mdi, hass, hassio and hademo all name an MDI icon
  // (mini-graph-card asks for `hass:thermometer`).
  const MDI_PREFIXES = ['mdi', 'hass', 'hassio', 'hademo'];
  // HA's ha-icon (src/components/ha-icon.ts): `:host { fill: currentcolor }`, and in its shadow root an ha-svg-icon
  // that gets the icon's path once it has loaded. No icon draws nothing (Bubble Card's button for an entity that
  // doesn't exist leaves its icon empty: never a stand-in house). A prefix that isn't MDI's goes to a custom iconset
  // or to iron-icon in HA, neither of which HA's page defines: nothing here either. A name with no prefix or nothing
  // after it gets the ha-svg-icon with no path, as in HA.
  customElements.define('ha-icon', class extends HTMLElement {
    static get observedAttributes() { return ['icon']; }
    constructor() {
      super();
      this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host{fill:currentcolor}</style>';
    }
    connectedCallback() { vitroUpgrade(this, ['icon']); this._render(); }
    attributeChangedCallback() { this._render(); }
    set icon(v) { this.setAttribute('icon', v || ''); }
    get icon() { return this.getAttribute('icon') || ''; }
    // Lit's: a card waits on it before it looks into the shadow root (modern-circular-gauge). It's drawn by then.
    get updateComplete() { return Promise.resolve(true); }
    _render() {
      const icon = this.getAttribute('icon') || '';
      if (icon === this._shown) return;
      this._shown = icon;
      const [prefix, name] = icon.split(':', 2);
      const mdi = !prefix || !name || MDI_PREFIXES.includes(prefix);
      if (!icon || !mdi) {
        if (this._svgIcon) { this._svgIcon.remove(); this._svgIcon = null; }
        return;
      }
      if (!this._svgIcon) {
        this._svgIcon = document.createElement('ha-svg-icon');
        this.shadowRoot.insertBefore(this._svgIcon, this.shadowRoot.firstChild);
      }
      const target = this._svgIcon;
      // A new icon drops the old path at once, as HA's willUpdate does.
      target.path = (prefix && name && iconPaths.get(name)) || undefined;
      if (!prefix || !name || iconPaths.has(name)) return;
      fetch('/__vitro/icon/' + encodeURIComponent(name))
        .then((r) => r.ok ? r.text() : '')
        .then((svg) => {
          const m = /\sd="([^"]*)"/.exec(svg);
          if (!m || !m[1]) return;
          iconPaths.set(name, m[1]);
          // Only while this element still asks for that icon: a later one may already be drawn.
          if (this._shown === icon && this._svgIcon === target) target.path = m[1];
        })
        .catch(() => {});
    }
  });
}
// More HA elements upstream HACS cards render or extend (button-card, mini-media-player, …). Each is defined only
// when nothing else did, so a card bundle that ships its own wins.
const vitroDefine = (name, cls) => { if (!customElements.get(name)) customElements.define(name, cls); };
function vitroReflect(cls, props) {
  // A property per attribute, both ways, as Lit and Polymer elements behave.
  for (const p of props) {
    Object.defineProperty(cls.prototype, p, {
      configurable: true,
      get() { return this.getAttribute(p); },
      set(v) { if (v === null || v === undefined || v === false) this.removeAttribute(p); else this.setAttribute(p, v === true ? '' : String(v)); },
    });
  }
}
// A property set before the element upgraded sits on the instance and hides the class accessor: move it over.
function vitroUpgrade(el, props) {
  for (const p of props) {
    if (Object.prototype.hasOwnProperty.call(el, p)) { const v = el[p]; delete el[p]; el[p] = v; }
  }
}
const VITRO_DOMAIN_ICONS = {
  light: 'mdi:lightbulb', switch: 'mdi:flash', input_boolean: 'mdi:flash', fan: 'mdi:fan', cover: 'mdi:blinds',
  climate: 'mdi:thermostat', humidifier: 'mdi:air-humidifier', media_player: 'mdi:cast', lock: 'mdi:lock',
  person: 'mdi:account', device_tracker: 'mdi:account', sensor: 'mdi:eye', binary_sensor: 'mdi:checkbox-blank-circle',
  camera: 'mdi:video', weather: 'mdi:weather-partly-cloudy',
};
// The icon HA's frontend resolves for each entity's state (its registry, integration and device class icons), as the
// panel resolves it for its own cards: sent beside each state (snapshot and patch `icons`), as {icon, state}. On
// globalThis: the bridge module fills it, and runs on its own in the contract tests.
const vitroStateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
vitroDefine('iron-icon', class extends (customElements.get('ha-icon')) {});
vitroDefine('ha-state-icon', class extends HTMLElement {
  static get observedAttributes() { return ['icon']; }
  connectedCallback() { vitroUpgrade(this, ['icon', 'stateObj', 'hass']); this._render(); }
  attributeChangedCallback() { this._render(); }
  set icon(v) { this._icon = v || ''; this._render(); }
  get icon() { return this._icon || this.getAttribute('icon') || ''; }
  set stateObj(v) { this._stateObj = v; this._render(); }
  get stateObj() { return this._stateObj; }
  set hass(v) { this._hass = v; }
  get hass() { return this._hass; }
  // HA's ha-state-icon: the icon set on it, else the entity's own, else the one HA's icon data gives its state (the
  // panel's, sent beside the state: a number's mdi:ray-vertex, an on switch's mdi:toggle-switch-variant), else its
  // domain's; with neither an icon nor a state object, nothing (it used to draw a house). A domain HA has no icon
  // for: DEFAULT_DOMAIN_ICON, mdi:bookmark.
  _resolve() {
    if (this.icon) return this.icon;
    const st = this._stateObj;
    if (!st) return '';
    if (st.attributes && st.attributes.icon) return st.attributes.icon;
    const resolved = st.entity_id && vitroStateIcons[st.entity_id];
    // Resolved for the state the panel sent: a card that hands over a state object of its own keeps its domain's.
    if (resolved && resolved.state === st.state) return resolved.icon;
    const domain = st.entity_id ? String(st.entity_id).split('.')[0] : '';
    return VITRO_DOMAIN_ICONS[domain] || 'mdi:bookmark';
  }
  // As HA's (src/components/ha-state-icon.ts): no style of its own, and its ha-icon in its own shadow root, where a
  // card that draws the icon itself looks for it (modern-circular-gauge: ha-state-icon > ha-icon > ha-svg-icon > svg).
  _render() {
    if (!this.isConnected) return;
    const root = this.shadowRoot || this.attachShadow({ mode: 'open' });
    const icon = this._resolve();
    let inner = root.firstElementChild;
    if (!icon) { if (inner) inner.remove(); return; }
    if (!inner) {
      inner = document.createElement('ha-icon');
      root.appendChild(inner);
    }
    if (inner.getAttribute('icon') !== icon) inner.setAttribute('icon', icon);
  }
});
class VitroIconButton extends HTMLElement {
  static get observedAttributes() { return ['icon', 'path', 'disabled', 'label']; }
  connectedCallback() { vitroUpgrade(this, ['icon', 'path', 'label', 'disabled']); this._render(); }
  attributeChangedCallback() { this._render(); }
  set path(v) { this._path = v || ''; this._render(); }
  get path() { return this._path || this.getAttribute('path') || ''; }
  _render() {
    if (!this.isConnected) return;
    this.style.display = 'inline-flex';
    if (!this._button) {
      const kept = Array.from(this.childNodes);
      const b = document.createElement('button');
      b.type = 'button';
      b.style.cssText = 'border:0;background:transparent;color:inherit;cursor:pointer;padding:6px;display:inline-flex;align-items:center;justify-content:center;border-radius:50%;font:inherit';
      kept.forEach((n) => b.appendChild(n));
      this._slotted = kept;
      this._button = b;
      this.appendChild(b);
    }
    const b = this._button;
    b.disabled = this.hasAttribute('disabled');
    const label = this.getAttribute('label');
    if (label) b.setAttribute('aria-label', label); else b.removeAttribute('aria-label');
    const icon = this.icon;
    const path = this.path;
    if (icon) {
      b.textContent = '';
      const i = document.createElement('ha-icon');
      i.setAttribute('icon', icon);
      b.appendChild(i);
    } else if (path) {
      b.textContent = '';
      const ns = 'http://www.w3.org/2000/svg';
      const svg = document.createElementNS(ns, 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.style.cssText = 'width:var(--mdc-icon-size,24px);height:var(--mdc-icon-size,24px);fill:var(--icon-primary-color,currentColor)';
      const p = document.createElementNS(ns, 'path');
      p.setAttribute('d', path);
      svg.appendChild(p);
      b.appendChild(svg);
    } else if (this._slotted && !b.childNodes.length) {
      this._slotted.forEach((n) => b.appendChild(n));
    }
  }
}
vitroReflect(VitroIconButton, ['icon', 'label']);
Object.defineProperty(VitroIconButton.prototype, 'disabled', {
  configurable: true,
  get() { return this.hasAttribute('disabled'); },
  set(v) { if (v) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); },
});
// Polymer's paper-icon-button, which HA no longer defines: older cards still name it, with its `icon`.
vitroDefine('paper-icon-button', class extends VitroIconButton {});
// HA's ha-icon-button (frontend 20261125.1, src/components/ha-icon-button.ts) is an ha-button (src/components/ha-button.ts:
// Web Awesome's button, @home-assistant/webawesome 3.14.0-ha.2, MIT, dist/components/button/button.styles.js) in its own
// shadow root, appearance plain: a round box var(--ha-icon-button-size, 48px) square (the ha-button's height, and its
// width by `::part(base) { width: var(--wa-form-control-height); aspect-ratio: 1 }`), with a 1 px transparent border, its
// content centered in a flex label, in the host's color. `path` draws an ha-svg-icon there, and anything else the card
// puts inside shows through its slot. HA's has no `icon`: a card that wants one slots an ha-icon (mini-media-player,
// layout-card). Its look is on :host and in its shadow root, so a card's own rule wins as in HA. The stand-in used to be a
// 36 px light-DOM button with an inline display: mini-media-player's two rows of buttons drew 12 px short each.
const HA_ICON_BUTTON_CSS = ':host{display:inline-block;outline:none;--ha-button-height:var(--ha-icon-button-size,48px);' +
  'background:var(--ha-icon-button-background);border:var(--ha-icon-button-border);' +
  'border-radius:var(--ha-icon-button-border-radius);box-sizing:border-box}' +
  ':host *,:host *::before,:host *::after{box-sizing:inherit}' +
  // ha-button's :host and ha-icon-button's rule on it: its height, padding and radius come down as tokens. The padding
  // token's fallback (`--ha-space-2`, no var()) is no length, so `padding: 0 var(...)` falls back to no padding, as in HA.
  '.button{--wa-form-control-height:var(--ha-button-height,var(--button-height,40px));' +
  '--wa-form-control-padding-inline:var(--ha-icon-button-padding-inline,--ha-space-2);' +
  '--wa-form-control-border-radius:var(--ha-icon-button-border-radius,50%);--wa-color-on-normal:currentColor;' +
  'position:relative;isolation:isolate;display:inline-flex;align-items:center;justify-content:center;' +
  'text-decoration:none;user-select:none;-webkit-user-select:none;white-space:nowrap;vertical-align:middle;' +
  'cursor:pointer;margin:0;padding:0 var(--wa-form-control-padding-inline);font-family:inherit;' +
  'font-size:var(--ha-font-size-m,14px);line-height:1;font-weight:var(--ha-font-weight-medium,500);' +
  'height:var(--wa-form-control-height);width:var(--wa-form-control-height);aspect-ratio:1;' +
  'border-radius:var(--wa-form-control-border-radius);border-style:var(--wa-form-control-border-style,solid);' +
  'border-width:var(--wa-form-control-border-width,1px);border-color:transparent;' +
  'color:var(--wa-color-on-normal);background-color:transparent;-webkit-tap-highlight-color:transparent;' +
  'transition:background-color var(--ha-animation-duration-fast,.15s) ease-out;outline-offset:-4px}' +
  '.button::after{content:"";position:absolute;inset:0;z-index:-1;border-radius:var(--ha-icon-button-border-radius,50%);' +
  'background-color:currentColor;opacity:0;pointer-events:none}' +
  ':host([selected]) .button::after{opacity:.1}' +
  '@media (hover:hover){:host(:hover:not([disabled])) .button::after{opacity:.1}}' +
  // Disabled: ha-button's plain look (`.button.disabled { color: var(--ha-color-on-disabled-quiet) }`), and Web
  // Awesome's `:host([disabled]) { opacity: .5; cursor: not-allowed }` on the ha-button, which is the button here.
  '.button:disabled{cursor:not-allowed;color:var(--ha-color-on-disabled-quiet);opacity:.5}' +
  '.label{display:flex;overflow:var(--ha-button-label-overflow,visible);text-overflow:ellipsis;padding:var(--ha-space-1,4px) 0}';
class VitroHaIconButton extends HTMLElement {
  static get observedAttributes() { return ['disabled', 'selected', 'path', 'label', 'hide-title']; }
  constructor() {
    super();
    // As HA renders it: the button (ha-button's part base), its label, then an ha-svg-icon for a path or a span around
    // the slot. The style goes last: Lit's styles are no child at all.
    const root = this.attachShadow({ mode: 'open', delegatesFocus: true });
    root.innerHTML = '<button part="base" class="button" type="button"><span part="label" class="label"></span></button>' +
      '<style>' + HA_ICON_BUTTON_CSS + '</style>';
    this._button = root.querySelector('button');
    this._label = root.querySelector('.label');
  }
  connectedCallback() { vitroUpgrade(this, ['path', 'label', 'disabled', 'selected', 'hideTitle']); this._render(); }
  attributeChangedCallback() { this._render(); }
  // Lit properties with an attribute each, as HA declares them: the property once set, else the attribute.
  set path(v) { this._path = v || undefined; this._render(); }
  get path() { return this._path !== undefined ? this._path : (this.getAttribute('path') || undefined); }
  set label(v) { this._labelText = v; this._render(); }
  get label() { return this._labelText !== undefined ? this._labelText : (this.hasAttribute('label') ? this.getAttribute('label') : undefined); }
  set hideTitle(v) { this._hideTitle = !!v; this._render(); }
  get hideTitle() { return !!this._hideTitle || this.hasAttribute('hide-title'); }
  _render() {
    const b = this._button;
    b.disabled = this.disabled;
    const label = this.label === undefined || this.label === null ? '' : String(this.label);
    if (label) b.setAttribute('aria-label', label); else b.removeAttribute('aria-label');
    b.title = this.hideTitle ? '' : label;
    const path = this.path;
    let inner = this._label.firstElementChild;
    if (path) {
      if (!inner || inner.localName !== 'ha-svg-icon') {
        inner = document.createElement('ha-svg-icon');
        inner.setAttribute('aria-hidden', 'true');
        this._label.textContent = '';
        this._label.appendChild(inner);
      }
      inner.path = path;
    } else if (!inner || inner.localName !== 'span') {
      const span = document.createElement('span');
      span.appendChild(document.createElement('slot'));
      this._label.textContent = '';
      this._label.appendChild(span);
    }
  }
}
// `disabled` and `selected` reflect, as HA declares them.
for (const p of ['disabled', 'selected']) {
  Object.defineProperty(VitroHaIconButton.prototype, p, {
    configurable: true,
    get() { return this.hasAttribute(p); },
    set(v) { if (v) this.setAttribute(p, ''); else this.removeAttribute(p); },
  });
}
vitroDefine('ha-icon-button', VitroHaIconButton);
class VitroSlider extends HTMLElement {
  static get observedAttributes() { return ['min', 'max', 'step', 'value', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['min', 'max', 'step', 'value', 'disabled']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'block';
    const i = document.createElement('input');
    i.type = 'range';
    i.style.cssText = 'width:100%;margin:0;accent-color:var(--slider-color, var(--primary-color))';
    const relay = (type) => (ev) => {
      ev.stopPropagation();
      this._value = Number(i.value);
      this.dispatchEvent(new Event(type, { bubbles: true, composed: true }));
    };
    i.addEventListener('input', relay('input'));
    i.addEventListener('change', relay('change'));
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() {
    const i = this._ensure();
    i.min = String(this.min);
    i.max = String(this.max);
    i.step = String(this.step);
    i.value = String(this.value);
    i.disabled = this.disabled;
  }
  _num(name, fallback) { const a = this.getAttribute(name); return a === null || a === '' || isNaN(Number(a)) ? fallback : Number(a); }
  get min() { return this._min !== undefined ? this._min : this._num('min', 0); }
  set min(v) { this._min = Number(v); this._sync(); }
  get max() { return this._max !== undefined ? this._max : this._num('max', 100); }
  set max(v) { this._max = Number(v); this._sync(); }
  get step() { return this._step !== undefined ? this._step : this._num('step', 1); }
  set step(v) { this._step = Number(v); this._sync(); }
  get value() { return this._value !== undefined ? this._value : this._num('value', 0); }
  set value(v) { this._value = Number(v); this._sync(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._sync(); }
}
// Polymer's paper-slider, which HA no longer defines: mini-media-player extends it at import when ha-slider isn't there.
vitroDefine('paper-slider', VitroSlider);
// HA's ha-slider (frontend 20261125.1, src/components/ha-slider.ts) is Web Awesome's slider (@home-assistant/webawesome
// 3.14.0-ha.2, MIT: dist/components/slider/slider.js render(), slider.styles.js, and the host, size and form-control
// styles under dist/styles/component/) with HA's look on top (ha-slider.ts lines 17-122): a 4 px round track in
// --ha-slider-track-color (else --disabled-color), the part up to the value in --ha-slider-indicator-color and a 16 px
// round thumb with no border in --ha-slider-thumb-color (both else --primary-color; 20 px at size m), on a host 200 px
// wide (100 px at least) that is as tall as its track: the slider's 14 px of touch padding above and below sits in
// a negative margin. Nothing moves on its own: no transition, so it draws settled. The stand-in used to be an
// <input type=range>, the browser's 20 px slider in the accent color (blue), not HA's.
// Not drawn: the tooltip with the value that HA's shows while a finger drags it (with-tooltip), markers, references and
// the vertical and range sliders, which no card in the corpus asks for.
const HA_SLIDER_CSS = ':host{box-sizing:border-box}:host *,:host *::before,:host *::after{box-sizing:inherit}' +
  '[hidden],:host([hidden]){display:none!important}' +
  // size.styles.js: the host's font size (only em sizes read it, and HA's are px).
  ':host([size="s"]),:host([size="small"]){font-size:var(--wa-font-size-s)}' +
  ':host([size="m"]),:host([size="medium"]){font-size:var(--wa-font-size-m)}' +
  // form-control.styles.js
  ':host{display:flex;flex-direction:column}' +
  '[part~=hint]{display:block;margin-block-start:.5em;font-size:var(--wa-font-size-smaller)}' +
  '[part~=hint]:not(.has-slotted){display:none}' +
  // slider.styles.js, horizontal and single-valued
  ':host{--track-size:.5em;--thumb-width:1.4em;--thumb-height:1.4em;--marker-width:.1875em;--marker-height:.1875em}' +
  '#slider{touch-action:none}#slider:focus{outline:none}' +
  '#track{position:relative;border-radius:9999px;background:var(--wa-color-neutral-fill-normal);isolation:isolate}' +
  '.horizontal #track{height:var(--track-size)}' +
  '.disabled #track{cursor:not-allowed;opacity:.5}' +
  '#indicator{position:absolute;border-radius:inherit;background-color:var(--wa-form-control-activated-color)}' +
  '#indicator:dir(ltr){right:calc(100% - max(var(--start),var(--end)));left:min(var(--start),var(--end))}' +
  '#indicator:dir(rtl){right:min(var(--start),var(--end));left:calc(100% - max(var(--start),var(--end)))}' +
  '.horizontal #indicator{top:0;height:100%}' +
  '#thumb{z-index:3;position:absolute;width:var(--thumb-width);height:var(--thumb-height);' +
  'border:solid .125em var(--wa-color-surface-default);border-radius:50%;' +
  'background-color:var(--wa-form-control-activated-color);cursor:pointer}' +
  '.disabled #thumb{cursor:inherit}' +
  '.horizontal #thumb{top:calc(50% - var(--thumb-height) / 2)}' +
  '.horizontal #thumb:dir(ltr){right:auto;left:calc(var(--position) - var(--thumb-width) / 2)}' +
  '.horizontal #thumb:dir(rtl){right:calc(var(--position) - var(--thumb-width) / 2);left:auto}' +
  // ha-slider.ts
  ':host{--track-size:var(--ha-slider-track-size,4px);--marker-height:calc(var(--ha-slider-track-size,4px) / 2);' +
  '--marker-width:calc(var(--ha-slider-track-size,4px) / 2);--wa-color-surface-default:var(--card-background-color);' +
  '--wa-color-neutral-fill-normal:var(--ha-slider-track-color,var(--disabled-color));' +
  'min-width:100px;min-inline-size:100px;width:200px}' +
  '#slider{padding-block:14px;margin-block:-14px}' +
  '#thumb{border:none;background-color:var(--ha-slider-thumb-color,var(--primary-color));overflow:hidden}' +
  '#thumb:after{content:"";border-radius:50%;position:absolute;width:calc(var(--thumb-width) * 2 + 8px);' +
  'height:calc(var(--thumb-height) * 2 + 8px);left:calc(-50% - 4px);top:calc(-50% - 4px);cursor:pointer}' +
  '#slider:focus-visible:not(.disabled) #thumb{outline:var(--wa-focus-ring)}' +
  '#track:after{content:"";position:absolute;top:calc(-50% - 4px);left:0;width:100%;' +
  'height:calc(var(--track-size) * 2 + 8px);cursor:pointer}' +
  '#indicator{background-color:var(--ha-slider-indicator-color,var(--primary-color))}' +
  ':host([size="m"]){--thumb-width:20px;--thumb-height:20px}' +
  ':host([size="s"]){--thumb-width:16px;--thumb-height:16px}';
class VitroHaSlider extends HTMLElement {
  static get observedAttributes() { return ['min', 'max', 'step', 'value', 'disabled', 'readonly', 'size', 'indicator-offset']; }
  constructor() {
    super();
    // As Web Awesome renders a single-valued slider: the label (empty, no height), the slider with its track, the
    // indicator and the thumb in it, and the hint (hidden while empty). The style goes last, as Lit's are no child.
    const root = this.attachShadow({ mode: 'open' });
    root.innerHTML = '<label id="label" part="label" class="vh"><slot name="label"></slot></label>' +
      '<div id="slider" part="slider" class="s small horizontal" role="slider" aria-orientation="horizontal" ' +
      'aria-labelledby="label" aria-describedby="hint" tabindex="0">' +
      '<div id="track" part="track"><div id="indicator" part="indicator"></div>' +
      '<span id="thumb" part="thumb"></span></div>' +
      '<div id="hint" part="hint"><slot name="hint"></slot></div></div>' +
      '<style>' + HA_SLIDER_CSS + '</style>';
    this._slider = root.getElementById('slider');
    this._track = root.getElementById('track');
    this._indicator = root.getElementById('indicator');
    this._thumb = root.getElementById('thumb');
    this._dragging = false;
    // Web Awesome's DraggableElement on the slider (internal/drag.js) and its start, move and stop (slider.js
    // firstUpdated): a press sets the value where it lands, a move follows it, each new value fires `input`, and the
    // release fires `change` when the value moved.
    const move = (ev) => this._setFromX(ev.clientX);
    const stop = () => {
      document.removeEventListener('pointermove', move);
      document.removeEventListener('pointerup', stop);
      document.removeEventListener('pointercancel', stop);
      this._dragging = false;
      if (this.value !== this._startValue) this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
      this._startValue = undefined;
    };
    this._slider.addEventListener('pointerdown', (ev) => {
      if (this.disabled || this.readonly || this._dragging || ev.buttons > 1) return;
      this._dragging = true;
      this._rect = this._track.getBoundingClientRect();
      this._startValue = this.value;
      document.addEventListener('pointermove', move, { passive: true });
      document.addEventListener('pointerup', stop);
      document.addEventListener('pointercancel', stop);
      this._setFromX(ev.clientX);
    });
    this._slider.addEventListener('keydown', (ev) => this._key(ev));
  }
  connectedCallback() {
    vitroUpgrade(this, ['min', 'max', 'step', 'value', 'disabled', 'readonly', 'size', 'indicatorOffset']);
    // ha-slider's `size` defaults to "s" and reflects; its connectedCallback takes the main window's direction.
    if (!this.hasAttribute('size')) this.setAttribute('size', this._size || 's');
    this.dir = document.dir;
    this._render();
  }
  attributeChangedCallback() { this._render(); }
  _num(name, fallback) { const a = this.getAttribute(name); return a === null || a === '' || isNaN(Number(a)) ? fallback : Number(a); }
  get min() { return this._min !== undefined ? this._min : this._num('min', 0); }
  set min(v) { this._min = Number(v); this._render(); }
  get max() { return this._max !== undefined ? this._max : this._num('max', 100); }
  set max(v) { this._max = Number(v); this._render(); }
  get step() { return this._step !== undefined ? this._step : this._num('step', 1); }
  set step(v) { this._step = Number(v); this._render(); }
  // Web Awesome's: the `value` attribute is the default, the property the value, clamped to min and max either way.
  get value() {
    const v = this._value !== undefined ? this._value : this._num('value', this.min);
    return Math.min(Math.max(v, this.min), this.max);
  }
  set value(v) { this._value = Number(v); this._render(); }
  get indicatorOffset() { return this._offset !== undefined ? this._offset : this._num('indicator-offset', undefined); }
  set indicatorOffset(v) { this._offset = v === undefined || v === null ? undefined : Number(v); this._render(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._render(); }
  get readonly() { return this._readonly !== undefined ? this._readonly : this.hasAttribute('readonly'); }
  set readonly(v) { this._readonly = !!v; this._render(); }
  get size() { return this.getAttribute('size') || this._size || 's'; }
  set size(v) { this._size = v; if (this.isConnected) this.setAttribute('size', v); }
  _pct(v) { return this.max === this.min ? 0 : Math.min(Math.max((v - this.min) / (this.max - this.min) * 100, 0), 100); }
  _render() {
    if (!this._slider) return;
    const value = this.value;
    const size = this.size;
    const cls = ['horizontal'];
    if (size === 's' || size === 'small') cls.push('s', 'small');
    else if (size === 'm' || size === 'medium') cls.push('m', 'medium');
    else if (size === 'l' || size === 'large') cls.push('l', 'large');
    else if (size === 'xs' || size === 'xl') cls.push(size);
    if (this.disabled) cls.push('disabled');
    this._slider.className = cls.join(' ');
    const offset = typeof this.indicatorOffset === 'number' && !isNaN(this.indicatorOffset) ? this.indicatorOffset : this.min;
    this._indicator.style.setProperty('--start', this._pct(offset) + '%');
    this._indicator.style.setProperty('--end', this._pct(value) + '%');
    this._thumb.style.setProperty('--position', this._pct(value) + '%');
    const s = this._slider;
    s.setAttribute('aria-disabled', this.disabled ? 'true' : 'false');
    s.setAttribute('aria-readonly', this.disabled ? 'true' : 'false');
    s.setAttribute('aria-valuemin', String(this.min));
    s.setAttribute('aria-valuenow', String(value));
    s.setAttribute('aria-valuemax', String(this.max));
    s.tabIndex = this.disabled ? -1 : 0;
  }
  // Web Awesome's clampAndRoundToStep and getValueFromCoordinates (horizontal).
  _round(v) {
    const precision = (String(this.step).split('.')[1] || '').replace(/0+$/g, '').length;
    v = Math.round(v / this.step) * this.step;
    v = Math.min(Math.max(v, this.min), this.max);
    return parseFloat(v.toFixed(precision));
  }
  _setFromX(x) {
    const r = this._rect;
    if (!r || !r.width) return;
    const rtl = getComputedStyle(this).direction === 'rtl';
    const rel = rtl ? r.right - x : x - r.left;
    const old = this.value;
    this.value = this._round(this.min + (this.max - this.min) * (rel / r.width));
    if (this.value !== old) this.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true }));
  }
  // Web Awesome's handleKeyDown: arrows a step, Page keys a tenth, Home and End the ends; `input`, then `change`.
  _key(ev) {
    if (this.disabled || this.readonly) return;
    const rtl = getComputedStyle(this).direction === 'rtl';
    const cur = this.value;
    let next = cur;
    switch (ev.key) {
      case 'ArrowUp': case (rtl ? 'ArrowLeft' : 'ArrowRight'): next = this._round(cur + this.step); break;
      case 'ArrowDown': case (rtl ? 'ArrowRight' : 'ArrowLeft'): next = this._round(cur - this.step); break;
      case 'Home': next = this.min; break;
      case 'End': next = this.max; break;
      case 'PageUp': next = this._round(Math.max(cur + (this.max - this.min) / 10, cur + this.step)); break;
      case 'PageDown': next = this._round(Math.min(cur - (this.max - this.min) / 10, cur - this.step)); break;
      default: return;
    }
    ev.preventDefault();
    if (next === cur) return;
    this.value = next;
    this.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true }));
    this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
  }
}
vitroDefine('ha-slider', VitroHaSlider);
vitroDefine('ha-switch', class extends HTMLElement {
  static get observedAttributes() { return ['checked', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['checked', 'disabled']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'inline-flex';
    const i = document.createElement('input');
    i.type = 'checkbox';
    i.style.cssText = 'margin:0;accent-color:var(--switch-checked-color, var(--primary-color))';
    i.addEventListener('change', (ev) => {
      ev.stopPropagation();
      this._checked = i.checked;
      this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
    });
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() { const i = this._ensure(); i.checked = this.checked; i.disabled = this.disabled; }
  get checked() { return this._checked !== undefined ? this._checked : this.hasAttribute('checked'); }
  set checked(v) { this._checked = !!v; this._sync(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._sync(); }
});
function vitroRelativeTime(when, now) {
  const t = when instanceof Date ? when.getTime() : (typeof when === 'number' ? when : Date.parse(String(when)));
  if (!isFinite(t)) return '';
  const delta = Math.round(((now === undefined ? Date.now() : now) - t) / 1000);
  const ahead = delta < 0;
  const abs = Math.abs(delta);
  if (abs < 45) return 'just now';
  const steps = [[60, 'second'], [3600, 'minute'], [86400, 'hour'], [604800, 'day'], [2592000, 'week'], [31536000, 'month']];
  let n = abs;
  let unit = 'year';
  let div = 31536000;
  for (let k = 1; k < steps.length; k++) {
    if (abs < steps[k][0]) { unit = steps[k][1]; div = steps[k - 1][0]; break; }
  }
  if (unit === 'year' && abs < 31536000) { unit = 'month'; div = 2592000; }
  n = Math.max(1, Math.round(abs / div));
  const label = n + ' ' + unit + (n === 1 ? '' : 's');
  return ahead ? 'in ' + label : label + ' ago';
}
window.vitroRelativeTime = vitroRelativeTime;
vitroDefine('ha-relative-time', class extends HTMLElement {
  static get observedAttributes() { return ['datetime']; }
  connectedCallback() { vitroUpgrade(this, ['datetime', 'hass']); this._render(); this._timer = setInterval(() => this._render(), 60000); }
  disconnectedCallback() { clearInterval(this._timer); }
  attributeChangedCallback() { this._render(); }
  set datetime(v) { this._datetime = v; this._render(); }
  get datetime() { return this._datetime !== undefined ? this._datetime : this.getAttribute('datetime'); }
  set hass(v) { this._hass = v; }
  get hass() { return this._hass; }
  _render() {
    const v = this.datetime;
    this.textContent = v === null || v === undefined || v === '' ? '' : vitroRelativeTime(v);
  }
});
// HA's action-handler (action-handler-directive.ts), which cards bind their gestures to (Mushroom-style cards look it up
// in document.body and call bind(element, options)): a tap, a hold (500 ms) or a double tap (250 ms) fires `action`
// on the element, and a move, scroll or wheel cancels a press, as in HA. Without it such a card threw on render.
vitroDefine('action-handler', class extends HTMLElement {
  constructor() { super(); this.holdTime = 500; this.cancelled = false; this.scrolled = false; }
  connectedCallback() {
    this.style.display = 'none';
    if (this._wired) return;
    this._wired = true;
    ['touchcancel', 'mouseout', 'mouseup', 'touchmove', 'mousewheel', 'wheel', 'scroll'].forEach((type) => {
      document.addEventListener(type, () => {
        this.cancelled = true;
        // A scroll or a move, unlike the mouseup every click has: the press was a scroll, never a tap or a hold.
        if (type !== 'mouseup' && type !== 'mouseout' && type !== 'touchcancel') this.scrolled = true;
        if (this.timer) { clearTimeout(this.timer); this.timer = undefined; }
      }, { passive: true });
    });
  }
  bind(element, options) {
    const opts = options || {};
    const fire = (target, action) => target.dispatchEvent(new CustomEvent('action', { detail: { action }, bubbles: true, composed: true }));
    const prev = element.actionHandler;
    if (prev && JSON.stringify(prev.options) === JSON.stringify(opts)) return;
    // The taps the old binding still holds back for a double tap (one per click, on any of its descendants) never fire
    // under the new one (disabled, say). Only this element's: another element's pending taps stay.
    if (prev && prev.pendingTaps) {
      for (const id of prev.pendingTaps) {
        clearTimeout(id);
        if (this.dblClickTimeout === id) { this.dblClickTimeout = undefined; this.dblClickTarget = undefined; }
      }
      prev.pendingTaps.clear();
    }
    if (prev && prev.start) {
      element.removeEventListener('touchstart', prev.start);
      element.removeEventListener('touchend', prev.end);
      element.removeEventListener('touchcancel', prev.end);
      element.removeEventListener('mousedown', prev.start);
      element.removeEventListener('click', prev.end);
      element.removeEventListener('keydown', prev.key);
    }
    const handler = { options: opts, pendingTaps: new Set() };
    element.actionHandler = handler;
    if (opts.disabled) return;
    handler.start = () => {
      this.cancelled = false;
      this.scrolled = false;
      if (opts.hasHold) {
        this.held = false;
        this.timer = setTimeout(() => { this.held = true; }, this.holdTime);
      }
    };
    handler.end = (ev) => {
      if (ev.type === 'touchcancel' || (ev.type === 'touchend' && this.cancelled)) return;
      // A mouse press a wheel or scroll cancelled: its click is no hold (or tap) either.
      if (ev.type === 'click' && this.scrolled) { this.scrolled = false; return; }
      const target = ev.target;
      if (ev.cancelable) ev.preventDefault();
      if (opts.hasHold) { clearTimeout(this.timer); this.timer = undefined; }
      if (opts.hasHold && this.held) {
        fire(target, 'hold');
      } else if (opts.hasDoubleClick) {
        if ((ev.type === 'click' && ev.detail < 2) || !this.dblClickTimeout || this.dblClickTarget !== target) {
          const id = setTimeout(() => {
            handler.pendingTaps.delete(id);
            if (this.dblClickTimeout === id) { this.dblClickTimeout = undefined; this.dblClickTarget = undefined; }
            if (opts.hasTap !== false) fire(target, 'tap');
          }, 250);
          handler.pendingTaps.add(id);
          this.dblClickTimeout = id;
          this.dblClickTarget = target;
        } else {
          clearTimeout(this.dblClickTimeout);
          handler.pendingTaps.delete(this.dblClickTimeout);
          this.dblClickTimeout = undefined;
          this.dblClickTarget = undefined;
          fire(target, 'double_tap');
        }
      } else if (opts.hasTap !== false) {
        fire(target, 'tap');
      }
    };
    // Enter or Space is a tap: never the hold an earlier press left behind, and never one a pointer is timing now.
    handler.key = (ev) => {
      if (ev.key !== 'Enter' && ev.key !== ' ') return;
      clearTimeout(this.timer);
      this.timer = undefined;
      this.held = false;
      handler.end(ev);
    };
    if (!opts.keyboardOnly) {
      element.addEventListener('touchstart', handler.start, { passive: true });
      element.addEventListener('touchend', handler.end);
      element.addEventListener('touchcancel', handler.end);
      element.addEventListener('mousedown', handler.start, { passive: true });
      element.addEventListener('click', handler.end);
    }
    element.addEventListener('keydown', handler.key);
  }
});
vitroDefine('ha-ripple', class extends HTMLElement {});
vitroDefine('ha-spinner', class extends HTMLElement {});
vitroDefine('ha-formfield', class extends HTMLElement {});
// Web Awesome's tooltip, which HA's frontend defines (frontend 20261125.1, @home-assistant/webawesome, MIT): button-card
// draws its `tooltip` in one beside the card. HA's host is `display: inline-block; position: absolute`, out of the flow,
// and its popup shows the text only while it's open (a pointer hovers its anchor, or focuses it). Undefined, it drew its
// text in the card's flow under the name: an island 22 px taller than HA's card. The stand-in takes no room and its
// shadow root has no slot, so the text doesn't draw, and it never opens: a panel's finger doesn't hover.
vitroDefine('wa-tooltip', class extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host { display: inline-block; position: absolute; }</style>';
  }
});
vitroDefine('mwc-menu', class extends HTMLElement {});
vitroDefine('mwc-list-item', class extends HTMLElement {});
vitroDefine('ha-input', class extends HTMLElement {
  static get observedAttributes() { return ['value', 'placeholder', 'type', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['value']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'inline-block';
    const i = document.createElement('input');
    i.style.cssText = 'width:100%;box-sizing:border-box;font:inherit;color:inherit';
    i.addEventListener('input', () => { this._value = i.value; });
    i.addEventListener('change', () => { this._value = i.value; });
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() {
    const i = this._ensure();
    i.type = this.getAttribute('type') || 'text';
    i.placeholder = this.getAttribute('placeholder') || '';
    i.disabled = this.hasAttribute('disabled');
    i.value = this.value;
  }
  get value() { return this._value !== undefined ? this._value : (this.getAttribute('value') || ''); }
  set value(v) { this._value = v === null || v === undefined ? '' : String(v); this._sync(); }
});
// The latest hass object, for elements cards create through loadCardHelpers().
window.__vitroHass = null;
function vitroFallbackCard(c) {
  // A built-in card nested in a custom one (stack-in-card, auto-entities, mod-card): a calm summary, not HA's frontend.
  const card = document.createElement('ha-card');
  card.className = 'vitro-fallback';
  // Inline styles: inside another card's shadow root the page's own rules don't reach this card.
  card.style.cssText = 'padding:12px 16px;display:block';
  let cfg = c || {};
  const ids = () => {
    const list = [];
    if (cfg.entity) list.push(cfg.entity);
    for (const e of (cfg.entities || [])) {
      const id = typeof e === 'string' ? e : (e && e.entity);
      if (id) list.push(id);
    }
    return list;
  };
  const render = () => {
    const hass = card._hass;
    const list = ids();
    // Text goes in through textContent only: names and states never become markup.
    card.innerHTML = (cfg.title ? '<div class="vitro-title" style="font-size:1.15em;font-weight:500;padding-bottom:8px"></div>' : '') +
      list.map(() => '<div class="vitro-row" style="display:flex;justify-content:space-between;align-items:center;gap:12px;padding:6px 0"><span></span><span class="vitro-state" style="color:var(--secondary-text-color)"></span></div>').join('');
    if (cfg.title) card.querySelector('.vitro-title').textContent = cfg.title;
    const rowEls = card.querySelectorAll('.vitro-row');
    list.forEach((id, i) => {
      const st = hass && hass.states ? hass.states[id] : undefined;
      rowEls[i].children[0].textContent = (st && st.attributes && st.attributes.friendly_name) || id;
      rowEls[i].children[1].textContent = st && hass ? hass.formatEntityState(st) : '';
    });
    if (!cfg.title && !rowEls.length) card.textContent = cfg.type || 'card';
  };
  // Its own config where card-mod looks for one (findConfig: `_config` before the host's), so the card_mod of the card
  // around it never styles it.
  card._config = cfg;
  card.setConfig = (next) => { cfg = next || {}; card._config = cfg; render(); };
  Object.defineProperty(card, 'hass', { get() { return card._hass; }, set(h) { card._hass = h; render(); } });
  card.getCardSize = () => 1 + ids().length;
  render();
  return card;
}
function vitroCreateCardElement(c) {
  const cfg = c || {};
  const type = String(cfg.type || '');
  if (!type.startsWith('custom:')) {
    const el = vitroFallbackCard(cfg);
    if (window.__vitroHass) el.hass = window.__vitroHass;
    return el;
  }
  const t = type.slice(7);
  const el = document.createElement(t);
  const configure = () => {
    try { if (typeof el.setConfig === 'function') el.setConfig(cfg); } catch (e) { console.warn('setConfig', t, e); }
    if (window.__vitroHass && !el.hass) el.hass = window.__vitroHass;
  };
  if (customElements.get(t)) configure();
  else customElements.whenDefined(t).then(() => { if (customElements.upgrade) customElements.upgrade(el); configure(); });
  return el;
}
window.loadCardHelpers = () => Promise.resolve({
  createCardElement: vitroCreateCardElement,
  createHuiElement: (c) => vitroCreateCardElement(c),
  importMoreInfoControl: () => Promise.resolve(),
});
</script>
<script>
${FRONTEND_WATCH_JS.replace(SCRIPT_END, "<\\\\/$1")}
</script>
<script>
${FORMAT_DURATION_JS.replace(SCRIPT_END, "<\\\\/$1")}
</script>
$resourceScripts
</head>
<body>
<div id="vitro-spill" aria-hidden="true"></div>
<div id="mount"></div>
<script type="module">
// The island server's capability: the proxy and the bridge answer only under it (or a request this page's address is
// the Referer of). The page's address, kept: a card's history.pushState must not take it away (see wireEvents).
const VITRO_BASE = $baseJson;
const VITRO_PAGE = location.pathname + location.search;
// A path on Home Assistant, as a card means it: this page's own addresses without the capability.
function vitroHaPath(p) {
  return VITRO_BASE && typeof p === 'string' && (p === VITRO_BASE || p.startsWith(VITRO_BASE + '/')) ? (p.slice(VITRO_BASE.length) || '/') : p;
}
const rawStates = {};
let haConfig = $haCfgJson;
const haUser = $haUserJson;
const haLocale = $haLocaleJson;
let accessToken = $tokenJson;
const wsPending = new Map();
// Lines waiting for the bridge: { line, id } (id: the call's, when it is one).
const outQueue = [];
// A call that can't go out within this long is rejected and leaves the queue: never sent much later, when the
// user may no longer expect it.
const QUEUED_CALL_MS = 5000;
let wsId = 1;
let sock = null;
let bridgeOpened = false;

function sendBridge(obj, id) {
  const line = JSON.stringify(obj) + '\n';
  if (sock && sock.readyState === WebSocket.OPEN) { sock.send(line); return true; }
  outQueue.push({ line, id });
  return false;
}

// True once the card walked hass.states: the island follows every entity, so no single lookup needs a watch.
let walksAll = false;
const statesHandler = {
  get(target, prop) {
    if (!walksAll && typeof prop === 'string' && prop.includes('.')) {
      sendBridge({ type: 'watch', entity_id: prop });
    }
    return target[prop];
  },
  // Object.keys/values/entries, for…in, spreads: HA's frontend hands a card every state, so a card that walks them
  // asks (once) for all of them. Cards that only look entities up by id never pay for that.
  ownKeys(target) {
    if (!walksAll) {
      walksAll = true;
      sendBridge({ type: 'watchAll' });
    }
    return Reflect.ownKeys(target);
  },
};
// HA's frontend hands a card a new `states` object whenever a state changes, an unchanged entity keeping its own
// object: cards compare oldHass.states[id] with hass.states[id] to skip renders (HA's hasConfigOrEntityChanged).
// One proxy over the live map made every old hass read the new states, so such a card never saw a change, and one
// that first rendered before the bridge's snapshot stayed blank (#885). Each change gets a copy of its own.
let statesView = null;
function currentStates() {
  if (!statesView) statesView = new Proxy(Object.assign({}, rawStates), statesHandler);
  return statesView;
}

// hass.entities, devices, areas and floors, as HA's frontend has them: asked for (once) when a card first reads one.
const registries = { entities: {}, devices: {}, areas: {}, floors: {} };
let registriesAsked = false;

function askRegistries() {
  if (registriesAsked) return;
  registriesAsked = true;
  sendBridge({ type: 'registries' });
}
// True once the registries came: before that, names are HA's own "without context" ones (the friendly name).
let registriesIn = false;

// HA's formatEntityName (common/entity/compute_entity_name_display.ts, frontend 20261125.1): an entity's name made of
// its own name, its device's, its parent device's, its area's and its floor's, from the registries, as a card's `name`
// config asks (a string, one item or a list of { type } / { type: 'text', text } items). Mushroom 5.3 names every
// entity with it on HA 2026.4 and later.
const VITRO_DEFAULT_NAME = ['parent_device', 'device', 'entity'];
function vitroStateName(s) {
  const a = (s && s.attributes) || {};
  const id = String((s && s.entity_id) || '');
  return a.friendly_name === undefined ? id.slice(id.indexOf('.') + 1).replace(/_/g, ' ') : String(a.friendly_name == null ? '' : a.friendly_name);
}
function vitroTrimmed(v) { return v == null ? undefined : String(v).trim(); }
function vitroNameParts(stateObj, followContext) {
  const entry = registries.entities[stateObj.entity_id];
  if (!entry) return { entity: vitroStateName(stateObj) };
  const devices = registries.devices;
  const device = entry.device_id ? devices[entry.device_id] : undefined;
  const parent = device && device.parent_device_id ? devices[device.parent_device_id] : undefined;
  // A child device without an area of its own is in its parent's.
  const deviceArea = device ? (device.area_id || (parent ? parent.area_id : undefined)) : undefined;
  const area = (entry.area_id || deviceArea) ? registries.areas[entry.area_id || deviceArea] : undefined;
  const floor = area && area.floor_id ? registries.floors[area.floor_id] : undefined;
  const entityName = (entry.name != null ? entry.name : (entry.original_name != null ? String(entry.original_name) : undefined)) || undefined;
  const deviceName = (d) => vitroTrimmed(d.name_by_user || d.name);
  // As HA's backend: an owner adds its name only while the next_name_part links reach it; an entity with no name of
  // its own is named after its device.
  const nameDevice = !followContext || entry.next_name_part === 'device' || !entityName ? device : null;
  const nameParent = !followContext || (entry.next_name_part === 'device' && device && device.next_name_part === 'parent_device') ? parent : null;
  return {
    entity: entityName,
    device: nameDevice ? deviceName(nameDevice) : undefined,
    parent_device: nameParent ? deviceName(nameParent) : undefined,
    area: area ? vitroTrimmed(area.name) : undefined,
    floor: floor ? vitroTrimmed(floor.name) : undefined,
  };
}
function vitroFormatEntityName(stateObj, name, options) {
  if (typeof name === 'string') return name;
  const separator = options && options.separator != null ? options.separator : ' ';
  const items = name == null ? null : (Array.isArray(name) ? name : [name]);
  if (items && items.every((n) => n && n.type === 'text')) return items.map((n) => n.text).join(separator);
  // HA's formatter before its registry-aware one is in (computeEntityNameDisplayWithoutContext): the friendly name.
  askRegistries();
  if (!registriesIn || !stateObj) return stateObj ? vitroStateName(stateObj) : '';
  if (!items) {
    const parts = vitroNameParts(stateObj, true);
    return VITRO_DEFAULT_NAME.map((t) => parts[t]).filter((n) => n).join(separator) || vitroStateName(stateObj);
  }
  const parts = vitroNameParts(stateObj, false);
  const useDevice = !parts.entity && !items.some((i) => i && i.type === 'device');
  return items.map((i) => (i && i.type === 'text' ? i.text : parts[i && i.type === 'entity' && useDevice ? 'device' : (i && i.type)]))
    .filter((n) => n).join(separator);
}

function vitroTitle(s) {
  const t = String(s == null ? '' : s).replace(/_/g, ' ');
  return t ? t.charAt(0).toUpperCase() + t.slice(1) : t;
}

// HA's strings: its UI strings in the user's language and the backend's the panel has read (IslandStrings), fetched
// before the card is made. loadBackendTranslation adds to them. A key that isn't there is a miss.
let haStrings = {};
const stringsReady = fetch($stringsJson).then((r) => (r.ok ? r.json() : {})).then((got) => {
  if (!got || typeof got !== 'object') return;
  // What loadBackendTranslation brought meanwhile stays.
  haStrings = Object.assign({}, got, haStrings);
  if (cardEl) stringsChanged();
}).catch(() => {});

function vitroNumber(n) {
  try { return new Intl.NumberFormat(haLocale.language).format(n); } catch (e) { return String(n); }
}
const vitroPluralRules = {};
function vitroPluralCategory(n, ordinal) {
  const key = haLocale.language + (ordinal ? ':o' : '');
  try {
    const rules = vitroPluralRules[key] || (vitroPluralRules[key] = new Intl.PluralRules(haLocale.language, { type: ordinal ? 'ordinal' : 'cardinal' }));
    return rules.select(n);
  } catch (e) {
    return n === 1 ? 'one' : 'other';
  }
}
// The end of the {…} block that opens at [start], or -1.
// ICU's quoting: an apostrophe before { } # or | starts literal text up to the next lone apostrophe ('' inside is
// one apostrophe). The index of that closing apostrophe, or -1 when [i] starts no quote.
function vitroQuoteEnd(p, i) {
  if (p[i] !== "'" || !'{}#|'.includes(p[i + 1] || '')) return -1;
  for (let j = i + 1; j < p.length; j++) {
    if (p[j] !== "'") continue;
    if (p[j + 1] === "'") { j++; continue; }
    return j;
  }
  return p.length;
}
function vitroBlockEnd(p, start) {
  let depth = 0;
  for (let j = start; j < p.length; j++) {
    // '' is one apostrophe, never the start of a quote.
    if (p[j] === "'" && p[j + 1] === "'") { j++; continue; }
    const q = vitroQuoteEnd(p, j);
    if (q >= 0) { j = q; continue; }
    if (p[j] === '{') depth++;
    else if (p[j] === '}' && --depth === 0) return j;
  }
  return -1;
}
// A plural branch's own # (the number): not a quoted one, and not one inside a nested argument (a nested plural
// puts its own count there).
function vitroPound(branch, n) {
  let out = '';
  let depth = 0;
  for (let j = 0; j < branch.length; j++) {
    if (branch[j] === "'" && branch[j + 1] === "'") { out += "''"; j++; continue; }
    const q = vitroQuoteEnd(branch, j);
    if (q >= 0) { out += branch.slice(j, q + 1); j = q; continue; }
    const c = branch[j];
    if (c === '{') depth++;
    else if (c === '}') depth--;
    out += c === '#' && depth === 0 ? n : c;
  }
  return out;
}
// A plural or select block's options ("offset:1 =0 {…} one {…} other {…}").
function vitroMessageOptions(s) {
  const map = {};
  let offset = 0;
  let i = 0;
  while (i < s.length) {
    while (i < s.length && /\s/.test(s[i])) i++;
    if (i >= s.length) break;
    let j = i;
    while (j < s.length && !/[\s{]/.test(s[j])) j++;
    const key = s.slice(i, j);
    if (key.startsWith('offset:')) { offset = Number(key.slice(7)) || 0; i = j; continue; }
    while (j < s.length && /\s/.test(s[j])) j++;
    if (s[j] !== '{') break;
    const end = vitroBlockEnd(s, j);
    if (end < 0) break;
    map[key] = s.slice(j + 1, end);
    i = end + 1;
  }
  return { offset, map };
}
function vitroMessageArg(body, values) {
  const comma = body.indexOf(',');
  const name = (comma < 0 ? body : body.slice(0, comma)).trim();
  const has = Object.prototype.hasOwnProperty.call(values, name);
  const v = values[name];
  if (comma < 0) return has ? (typeof v === 'number' ? vitroNumber(v) : String(v)) : '{' + body + '}';
  const rest = body.slice(comma + 1);
  const comma2 = rest.indexOf(',');
  const kind = (comma2 < 0 ? rest : rest.slice(0, comma2)).trim();
  const opts = comma2 < 0 ? '' : rest.slice(comma2 + 1);
  if (kind === 'plural' || kind === 'selectordinal') {
    const n = Number(v);
    const { offset, map } = vitroMessageOptions(opts);
    let branch = map['=' + n];
    if (branch === undefined) branch = map[vitroPluralCategory(n - offset, kind === 'selectordinal')];
    if (branch === undefined) branch = map.other;
    return branch === undefined ? '' : vitroFormatMessage(vitroPound(branch, vitroNumber(n - offset)), values);
  }
  if (kind === 'select') {
    const { map } = vitroMessageOptions(opts);
    const branch = map[String(v)] !== undefined ? map[String(v)] : map.other;
    return branch === undefined ? '' : vitroFormatMessage(branch, values);
  }
  if (kind === 'number') return has ? vitroNumber(Number(v)) : '';
  return has ? String(v) : '';
}
// HA's message format (ICU, as its intl-messageformat reads it): {name}, {n, plural, =0 {…} one {…} other {…}} with
// #, {x, select, a {…} other {…}}, and '' for a quote. A value the call doesn't give stays as {name}.
function vitroFormatMessage(pattern, values) {
  let out = '';
  let i = 0;
  while (i < pattern.length) {
    const c = pattern[i];
    if (c === "'" && pattern[i + 1] === "'") { out += "'"; i += 2; continue; }
    const q = vitroQuoteEnd(pattern, i);
    if (q >= 0) { out += pattern.slice(i + 1, q).replace(/''/g, "'"); i = q + 1; continue; }
    if (c !== '{') { out += c; i++; continue; }
    const end = vitroBlockEnd(pattern, i);
    if (end < 0) { out += pattern.slice(i); break; }
    out += vitroMessageArg(pattern.slice(i + 1, end), values);
    i = end + 1;
  }
  return out;
}

// HA's localize: the string for [key] with its placeholders filled, "" for a key it doesn't have (so a card's
// `localize(key) || fallback` reaches its fallback). Placeholders come as one { name: value } object or as
// ('name', value, …) pairs.
function vitroLocalize(key, ...args) {
  if (!key) return '';
  const raw = haStrings[String(key)];
  if (typeof raw !== 'string') return '';
  const values = {};
  if (args.length === 1 && args[0] && typeof args[0] === 'object') Object.assign(values, args[0]);
  else for (let i = 0; i + 1 < args.length; i += 2) values[args[i]] = args[i + 1];
  if (raw.indexOf('{') < 0 && raw.indexOf("'") < 0) return raw;
  try { return vitroFormatMessage(raw, values); } catch (e) { return raw; }
}
// A new function whenever the strings change, as HA's is: a card that compares localize sees the change.
function makeLocalize() { return (key, ...args) => vitroLocalize(key, ...args); }

// HA's numberFormatToLocale, formatNumber and blankBeforeUnit (common/number/format_number.ts), on this page's Intl.
function vitroNumberLocale(l) {
  switch (l.number_format) {
    case 'comma_decimal': return ['en-US', 'en'];
    case 'decimal_comma': return ['de', 'es', 'it'];
    case 'space_comma': return ['fr', 'sv', 'cs'];
    case 'quote_decimal': return ['de-CH'];
    case 'system': return undefined;
    default: return l.language;
  }
}
function vitroFormatNumber(num, l, options) {
  l = l || haLocale;
  const o = Object.assign({ maximumFractionDigits: 2 }, options || {});
  if (typeof num === 'string' && (!options || (options.minimumFractionDigits === undefined && options.maximumFractionDigits === undefined))) {
    const digits = num.indexOf('.') > -1 ? num.split('.')[1].length : 0;
    o.minimumFractionDigits = digits;
    o.maximumFractionDigits = digits;
  }
  if (l.number_format !== 'none' && !Number.isNaN(Number(num))) return new Intl.NumberFormat(vitroNumberLocale(l), o).format(Number(num));
  if (!Number.isNaN(Number(num)) && num !== '' && l.number_format === 'none') {
    return new Intl.NumberFormat('en-US', Object.assign(o, { useGrouping: false })).format(Number(num));
  }
  return typeof num === 'string' ? num : String(num);
}
function vitroBlankBeforeUnit(unit, l) {
  if (unit === '°') return '';
  if (unit === '%') return ['cs', 'de', 'fi', 'fr', 'sk', 'sv'].includes((l || haLocale).language) ? ' ' : '';
  return ' ';
}

// HA's translated label for [state] of [stateObj] (the integration's, the device class's, the domain's), or "".
function vitroStateLabel(stateObj, state) {
  if (state === 'unavailable' || state === 'unknown') return vitroLocalize('state.default.' + state);
  const id = stateObj && stateObj.entity_id ? String(stateObj.entity_id) : '';
  const domain = id.split('.')[0];
  if (!domain) return '';
  // The integration's label needs the entity registry: asked for once (HA's frontend always has it), the domain's
  // label serving until it's here.
  askRegistries();
  const entry = registries.entities[id];
  const dc = stateObj.attributes ? stateObj.attributes.device_class : undefined;
  return (entry && entry.platform && entry.translation_key
      ? vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state.' + state) : '') ||
    (dc ? vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state.' + state) : '') ||
    vitroLocalize('component.' + domain + '.entity_component._.state.' + state);
}

// HA's computeStateDisplay and computeStateToParts (common/entity/compute_state_display.ts, frontend 20261125.1):
// numbers in the user's format with the registry's display precision and the translated unit, money in its
// currency, dates, times and timestamps in the user's language and time zone, then HA's translated state, then the
// state as it is. A duration in minutes, hours or days reads as one ("1h 30m"), through format-duration.js.
const VITRO_NUMBER_DOMAINS = ['counter', 'input_number', 'number'];
const VITRO_DATE_TIME_DOMAINS = new Set(['date', 'input_datetime', 'time']);
const VITRO_TIMESTAMP_DOMAINS = new Set(['ai_task', 'button', 'conversation', 'event', 'image', 'infrared', 'input_button',
  'notify', 'radio_frequency', 'scene', 'stt', 'tag', 'tts', 'wake_word', 'datetime']);
const VITRO_TIMESTAMP_CLASSES = ['timestamp', 'uptime'];
// data/sensor_entity_constants.ts: SensorDeviceClass less its non-numeric classes.
const VITRO_NUMERIC_SENSOR_CLASSES = new Set(['absolute_humidity', 'apparent_power', 'aqi', 'area', 'atmospheric_pressure',
  'battery', 'blood_glucose_concentration', 'carbon_dioxide', 'carbon_monoxide', 'conductivity', 'current', 'data_rate',
  'data_size', 'distance', 'duration', 'energy', 'energy_distance', 'energy_storage', 'frequency', 'gas', 'humidity',
  'illuminance', 'irradiance', 'moisture', 'monetary', 'nitrogen_dioxide', 'nitrogen_monoxide', 'nitrous_oxide', 'ozone',
  'ph', 'pm1', 'pm10', 'pm25', 'pm4', 'power', 'power_factor', 'precipitation', 'precipitation_intensity', 'pressure',
  'radon', 'reactive_energy', 'reactive_power', 'signal_strength', 'sound_pressure', 'speed', 'sulphur_dioxide',
  'temperature', 'temperature_delta', 'volatile_organic_compounds', 'volatile_organic_compounds_parts', 'voltage',
  'volume', 'volume_flow_rate', 'volume_storage', 'water', 'weight', 'wind_direction', 'wind_speed']);
const VITRO_MONETARY_PARTS = { integer: 'value', group: 'value', decimal: 'value', fraction: 'value', minusSign: 'value',
  plusSign: 'value', literal: 'literal', currency: 'unit' };

// HA's getNumberFormatOptions: the registry's display precision, or no decimals for a whole state with a whole step.
function vitroNumberOptions(state, attributes, entry) {
  const precision = entry ? entry.display_precision : undefined;
  if (precision !== undefined && precision !== null) return { maximumFractionDigits: precision, minimumFractionDigits: precision };
  if (Number.isInteger(Number(attributes && attributes.step)) && Number.isInteger(Number(state))) return { maximumFractionDigits: 0 };
  return undefined;
}
// HA's formatNumberToParts (common/number/format_number.ts).
function vitroNumberParts(num, options) {
  const l = haLocale;
  const o = Object.assign({ maximumFractionDigits: 2 }, options || {});
  if (typeof num === 'string' && (!options || (options.minimumFractionDigits === undefined && options.maximumFractionDigits === undefined))) {
    const digits = num.indexOf('.') > -1 ? num.split('.')[1].length : 0;
    o.minimumFractionDigits = digits;
    o.maximumFractionDigits = digits;
  }
  if (l.number_format !== 'none' && !Number.isNaN(Number(num))) return new Intl.NumberFormat(vitroNumberLocale(l), o).formatToParts(Number(num));
  if (!Number.isNaN(Number(num)) && num !== '' && l.number_format === 'none') {
    return new Intl.NumberFormat('en-US', Object.assign(o, { useGrouping: false })).formatToParts(Number(num));
  }
  return [{ type: 'literal', value: num }];
}
// HA's useAmPm and resolveTimeZone (common/datetime), and its formatDateTime, formatDate and formatTime.
function vitroAmPm(l) {
  if (l.time_format === 'language' || l.time_format === 'system') {
    const test = new Date('January 1, 2023 22:00:00').toLocaleString(l.time_format === 'language' ? l.language : undefined);
    return test.includes('10');
  }
  return l.time_format === '12';
}
function vitroTimeZone(l) {
  let local;
  try { local = Intl.DateTimeFormat().resolvedOptions().timeZone; } catch (e) {}
  return l.time_zone === 'local' && local ? local : ((haConfig && haConfig.time_zone) || local || 'UTC');
}
function vitroDateFormat(l, kind) {
  const amPm = vitroAmPm(l);
  const date = { year: 'numeric', month: 'long', day: 'numeric' };
  const time = { hour: kind === 'time' ? 'numeric' : (amPm ? 'numeric' : '2-digit'), minute: '2-digit', hourCycle: amPm ? 'h12' : 'h23' };
  const o = kind === 'date' ? date : kind === 'time' ? time : Object.assign({}, date, time);
  return new Intl.DateTimeFormat(l.language, Object.assign(o, { timeZone: vitroTimeZone(l) }));
}

function vitroStateParts(stateObj, state) {
  const s = state !== undefined && state !== null ? state : (stateObj ? stateObj.state : '');
  const str = String(s == null ? '' : s);
  // HA's words for it, or the state in words when the page has no strings for it (never an empty state).
  if (str === 'unknown' || str === 'unavailable') return [{ type: 'value', value: vitroLocalize('state.default.' + str) || vitroTitle(str) }];
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  const attributes = (stateObj && stateObj.attributes) || {};
  // The registry's display precision and translated unit: asked for once, as for the state's label.
  askRegistries();
  const entry = registries.entities[id];
  if (attributes.unit_of_measurement || attributes.state_class || VITRO_NUMBER_DOMAINS.includes(domain) ||
      (domain === 'sensor' && VITRO_NUMERIC_SENSOR_CLASSES.has(attributes.device_class))) {
    // A duration in minutes, hours or days at the entity's display precision; one DurationFormat refuses falls
    // through to the number with its unit (format-duration.js).
    if (attributes.device_class === 'duration' && attributes.unit_of_measurement && VITRO_DURATION_UNITS.includes(attributes.unit_of_measurement)) {
      try {
        return [{ type: 'value', value: vitroFormatDuration(haLocale, str, attributes.unit_of_measurement, entry ? entry.display_precision : undefined) }];
      } catch (e) {}
    }
    const options = vitroNumberOptions(str, attributes, entry);
    if (attributes.device_class === 'monetary') {
      let parts = [];
      try {
        parts = vitroNumberParts(str, Object.assign({ style: 'currency', currency: attributes.unit_of_measurement, minimumFractionDigits: 2 }, options || {}));
      } catch (e) {}
      if (parts.length) {
        const out = [];
        for (const part of parts) {
          const type = VITRO_MONETARY_PARTS[part.type];
          if (!type) continue;
          const last = out[out.length - 1];
          if (type === 'value' && last && last.type === 'value') last.value += part.value;
          else out.push({ type, value: part.value });
        }
        return out;
      }
    }
    const value = vitroNumberParts(str, options).map((p) => p.value).join('');
    const unit = (entry && entry.translation_key &&
      vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.unit_of_measurement')) ||
      attributes.unit_of_measurement;
    if (unit) return [{ type: 'value', value }, { type: 'literal', value: vitroBlankBeforeUnit(unit) }, { type: 'unit', value: unit }];
    return [{ type: 'value', value }];
  }
  if (VITRO_DATE_TIME_DOMAINS.has(domain)) {
    // Time-zone agnostic: in the browser's own zone, as HA has them.
    const l = Object.assign({}, haLocale, { time_zone: 'local' });
    try {
      const c = str.split(' ');
      if (c.length === 2) return [{ type: 'value', value: vitroDateFormat(l, 'dateTime').format(new Date(c.join('T'))) }];
      if (c.length === 1 && str.includes('-')) return [{ type: 'value', value: vitroDateFormat(l, 'date').format(new Date(str + 'T00:00')) }];
      if (c.length === 1 && str.includes(':')) {
        const today = new Date().toISOString().split('T')[0];
        return [{ type: 'value', value: vitroDateFormat(l, 'time').format(new Date(today + 'T' + str)) }];
      }
      return [{ type: 'value', value: str }];
    } catch (e) {
      return [{ type: 'value', value: str }];
    }
  }
  if (VITRO_TIMESTAMP_DOMAINS.has(domain) || (domain === 'sensor' && VITRO_TIMESTAMP_CLASSES.includes(attributes.device_class))) {
    try {
      return [{ type: 'value', value: vitroDateFormat(haLocale, 'dateTime').format(new Date(str)) }];
    } catch (e) {
      return [{ type: 'value', value: str }];
    }
  }
  // HA's last resort is the state as it is: for a domain whose labels HA's frontend has and this one has too (a state
  // they don't name). The page has only the domains the panel read; for another, HA would have its label, which is
  // most often the state in words ("Not home" for not_home).
  return [{ type: 'value', value: vitroStateLabel(stateObj, str) || (vitroHasDomainLabels(domain) ? str : vitroTitle(str)) }];
}

// The domains whose state labels (component.<domain>.entity_component.…) the page's strings hold, made again when they
// change.
let vitroLabelDomains = null;
let vitroLabelDomainsOf = null;
function vitroHasDomainLabels(domain) {
  if (vitroLabelDomainsOf !== haStrings) {
    vitroLabelDomainsOf = haStrings;
    vitroLabelDomains = new Set();
    for (const k of Object.keys(haStrings)) {
      const m = /^component\.([a-z0-9_]+)\.entity_component\./.exec(k);
      if (m) vitroLabelDomains.add(m[1]);
    }
  }
  return vitroLabelDomains.has(domain);
}

function vitroFormatState(stateObj, state) {
  return vitroStateParts(stateObj, state).map((p) => p.value).join('');
}

// HA's attribute formatters (common/entity/compute_attribute_display.ts and data/entity/entity_attributes.ts,
// frontend 20261028.5): numbers with HA's per-domain units and formatters, temperatures in the config's unit, and
// values and names in HA's translations. Dates are left as HA's translations or the value (a later port).
const VITRO_ATTRIBUTE_UNITS = {
  climate: { humidity: '%', current_humidity: '%', target_humidity_low: '%', target_humidity_high: '%', target_humidity_step: '%', min_humidity: '%', max_humidity: '%' },
  cover: { current_position: '%', current_tilt_position: '%' },
  fan: { percentage: '%' },
  humidifier: { humidity: '%', current_humidity: '%', min_humidity: '%', max_humidity: '%', target_humidity_step: '%' },
  light: { color_temp: 'mired', max_mireds: 'mired', min_mireds: 'mired', color_temp_kelvin: 'K', min_color_temp_kelvin: 'K', max_color_temp_kelvin: 'K', brightness: '%' },
  sun: { azimuth: '°', elevation: '°' },
  valve: { current_position: '%' },
  sensor: { battery_level: '%' },
  media_player: { volume_level: '%' },
};
const VITRO_ATTRIBUTE_FORMATTERS = {
  light: { brightness: (v) => Math.round((v / 255) * 100).toString() },
  media_player: { volume_level: (v) => Math.round(v * 100).toString() },
  input_datetime: { year: (v) => v.toString() },
};
const VITRO_TEMPERATURE_ATTRIBUTES = new Set(['temperature', 'current_temperature', 'target_temperature', 'target_temp_temp',
  'target_temp_high', 'target_temp_low', 'target_temp_step', 'min_temp', 'max_temp']);
function vitroWeatherUnit(stateObj, attr) {
  const a = stateObj.attributes || {};
  const units = (haConfig && haConfig.unit_system) || {};
  const length = units.length || '';
  switch (attr) {
    case 'visibility': return a.visibility_unit || length;
    case 'precipitation': return a.precipitation_unit || (length === 'km' ? 'mm' : 'in');
    case 'pressure': return a.pressure_unit || (length === 'km' ? 'hPa' : 'inHg');
    case 'apparent_temperature': case 'dew_point': case 'temperature': case 'templow': return a.temperature_unit || units.temperature;
    case 'wind_gust_speed': case 'wind_speed': return a.wind_speed_unit || length + '/h';
    case 'cloud_coverage': case 'humidity': case 'precipitation_probability': return '%';
    default: return a[attr + '_unit'] || '';
  }
}
function vitroAttributeParts(stateObj, attr, value) {
  const v = value !== undefined ? value : (stateObj && stateObj.attributes ? stateObj.attributes[attr] : undefined);
  if (v === null || v === undefined) return [{ type: 'value', value: vitroLocalize('state.default.unknown') || 'Unknown' }];
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  if (attr === 'device_class' && typeof v === 'string') {
    const name = vitroLocalize('component.' + domain + '.entity_component.' + v + '.name');
    if (name) return [{ type: 'value', value: name }];
  }
  if (typeof v === 'number') {
    const formatter = VITRO_ATTRIBUTE_FORMATTERS[domain] && VITRO_ATTRIBUTE_FORMATTERS[domain][attr];
    const shown = formatter ? formatter(v) : vitroFormatNumber(v);
    let unit = VITRO_ATTRIBUTE_UNITS[domain] && VITRO_ATTRIBUTE_UNITS[domain][attr];
    if (domain === 'weather') unit = vitroWeatherUnit(stateObj, attr);
    else if (VITRO_TEMPERATURE_ATTRIBUTES.has(attr)) unit = haConfig && haConfig.unit_system ? haConfig.unit_system.temperature : undefined;
    const parts = [{ type: 'value', value: shown }];
    if (unit) {
      const blank = vitroBlankBeforeUnit(unit);
      if (blank) parts.push({ type: 'literal', value: blank });
      parts.push({ type: 'unit', value: unit });
    }
    return parts;
  }
  if ((Array.isArray(v) && v.some((x) => x instanceof Object)) || (!Array.isArray(v) && v instanceof Object)) {
    return [{ type: 'value', value: JSON.stringify(v) }];
  }
  if (Array.isArray(v)) return [{ type: 'value', value: v.map((x) => vitroFormatAttribute(stateObj, attr, x)).join(', ') }];
  const entry = registries.entities[id];
  const dc = stateObj && stateObj.attributes ? stateObj.attributes.device_class : undefined;
  const shown = (entry && entry.translation_key && vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state_attributes.' + attr + '.state.' + v)) ||
    (dc && vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state_attributes.' + attr + '.state.' + v)) ||
    vitroLocalize('component.' + domain + '.entity_component._.state_attributes.' + attr + '.state.' + v) ||
    v;
  return [{ type: 'value', value: String(shown) }];
}
function vitroFormatAttribute(stateObj, attr, value) {
  return vitroAttributeParts(stateObj, attr, value).map((p) => p.value).join('');
}
function vitroAttributeName(stateObj, attr) {
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  const entry = registries.entities[id];
  const dc = stateObj && stateObj.attributes ? stateObj.attributes.device_class : undefined;
  return (entry && entry.translation_key && vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state_attributes.' + attr + '.name')) ||
    (dc && vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state_attributes.' + attr + '.name')) ||
    vitroLocalize('component.' + domain + '.entity_component._.state_attributes.' + attr + '.name') ||
    vitroLocalize('ui.components.attributes.names.' + attr) ||
    vitroTitle(String(attr).replace(/_/g, ' ').replace(/\bid\b/g, 'ID').replace(/\bip\b/g, 'IP').replace(/\bmac\b/g, 'MAC').replace(/\bgps\b/g, 'GPS'));
}

function vitroCallWS(msg) {
  return new Promise((resolve, reject) => {
    const id = wsId++;
    const entry = { resolve, reject, sent: false };
    wsPending.set(id, entry);
    entry.sent = sendBridge({ type: 'callWs', id, msg: msg || {} }, id);
    if (!entry.sent) {
      setTimeout(() => {
        if (entry.sent || wsPending.get(id) !== entry) return;
        wsPending.delete(id);
        const at = outQueue.findIndex((q) => q.id === id);
        if (at >= 0) outQueue.splice(at, 1);
        reject(new Error('Not connected'));
      }, QUEUED_CALL_MS);
    }
  });
}

// Same-origin: the island server proxies /api/... to Home Assistant with the panel's Bearer token.
function vitroCallApiRaw(method, path, parameters, headers) {
  const init = { method: String(method || 'GET').toUpperCase(), headers: Object.assign({}, headers || {}) };
  if (parameters !== undefined && parameters !== null && init.method !== 'GET') {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(parameters);
  }
  return fetch(VITRO_BASE + '/api/' + String(path || '').replace(/^\/+/, ''), init);
}

async function vitroCallApi(method, path, parameters, headers) {
  const r = await vitroCallApiRaw(method, path, parameters, headers);
  let body = null;
  if (r.status !== 204 && r.status !== 205) {
    const ct = r.headers.get('content-type') || '';
    const text = await r.text();
    body = text;
    if (ct.includes('application/json') && text) { try { body = JSON.parse(text); } catch (e) {} }
  }
  if (!r.ok) throw { error: (body && body.message) || ('Request failed: ' + r.status), status_code: r.status, body };
  return body;
}

// Who listens for HA's themes_updated on this page (card-mod): told when the panel sends a new theme after the first.
const vitroThemeListeners = new Set();
let vitroThemeSeen = false;
// hass.connection, as HA's own client (home-assistant-js-websocket's Connection) gives it to cards: commands and
// subscriptions go over the bridge to the panel's one connection. A subscription the panel starts on HA's connection
// is followed by its id (sid); the bridge sends its events, and the page asks for each again on a new bridge.
let haConnected = true;
// The panel's HA connection the page last heard of (`conn`'s epoch), and whether a new bridge still has to ask for the
// page's subscriptions (it does at its first `conn`).
let connEpoch = null;
let replayOnConn = false;
// Counts the connection's changes: a reconnect's preCheck answers for that reconnect only.
let connGeneration = 0;
const connListeners = new Map();
const pageSubs = new Map();
let nextSid = 1;
function sendIfOpen(obj) {
  if (!sock || sock.readyState !== WebSocket.OPEN) return false;
  sock.send(JSON.stringify(obj) + '\n');
  return true;
}
function subscribeLine(sid, entry) { return { type: 'subscribe', sid, msg: entry.msg, resubscribe: entry.resubscribe }; }
async function vitroSubscribeMessage(callback, message, options) {
  if (options && typeof options.preCheck === 'function' && !(await options.preCheck())) throw new Error('Pre-check failed');
  const sid = nextSid++;
  const entry = {
    callback, msg: Object.assign({}, message || {}), resubscribe: !options || options.resubscribe !== false, acked: false,
    preCheck: options && typeof options.preCheck === 'function' ? options.preCheck : null,
  };
  await new Promise((resolve, reject) => {
    entry.resolve = resolve;
    entry.reject = reject;
    pageSubs.set(sid, entry);
    // Sent now, or when the bridge opens (it sends every subscription the page holds).
    sendIfOpen(subscribeLine(sid, entry));
  });
  return async () => {
    if (pageSubs.get(sid) !== entry) return;
    pageSubs.delete(sid);
    sendIfOpen({ type: 'unsubscribe', sid });
  };
}
function fireConn(type, data) {
  const list = connListeners.get(type);
  if (!list) return;
  for (const cb of Array.from(list)) {
    // A listener that throws is the card's error, as in HA's client: the others still run.
    try { cb(vitroConnection, data); } catch (e) { setTimeout(() => { throw e; }, 0); }
  }
}
const vitroConnection = {
  get haVersion() { return String((haConfig && haConfig.version) || ''); },
  get connected() { return haConnected; },
  subscribeMessage: vitroSubscribeMessage,
  subscribeEvents(callback, eventType) {
    // HA's themes_updated, which card-mod listens for on every page: heard here from the panel's theme messages, not
    // through one Home Assistant subscription per island page.
    if (eventType === 'themes_updated' && typeof callback === 'function') {
      vitroThemeListeners.add(callback);
      return Promise.resolve(() => { vitroThemeListeners.delete(callback); return Promise.resolve(); });
    }
    const msg = { type: 'subscribe_events' };
    if (eventType) msg.event_type = eventType;
    return vitroSubscribeMessage(callback, msg);
  },
  sendMessage(message) { vitroCallWS(message).catch(() => {}); },
  sendMessagePromise(message) { return vitroCallWS(message); },
  ping() { return vitroCallWS({ type: 'ping' }); },
  addEventListener(type, cb) {
    if (typeof cb !== 'function') return;
    if (!connListeners.has(type)) connListeners.set(type, new Set());
    connListeners.get(type).add(cb);
  },
  removeEventListener(type, cb) {
    const list = connListeners.get(type);
    if (list) list.delete(cb);
  },
  fireEvent(type, data) { fireConn(type, data); },
  // The panel's own connection: a card can't close, suspend or reconnect it.
  close() {},
  reconnect() {},
  suspend() {},
  suspendReconnectUntil() {},
};

// HA's loadBackendTranslation: frontend/get_translations for a category (and integrations), merged into the strings.
// Each request goes once; it resolves with localize, which changes when new strings came (the card gets a new hass).
const backendAsked = new Map();
function vitroLoadBackendTranslation(category, integrations, configFlow) {
  const list = integrations === undefined || integrations === null ? null
    : (Array.isArray(integrations) ? integrations : [integrations]).map(String).sort();
  const flow = configFlow === undefined ? '' : String(!!configFlow);
  const key = category + '|' + (list ? list.join(',') : '*') + '|' + flow;
  const all = backendAsked.get(category + '|*|' + flow);
  let p = backendAsked.get(key) || (list ? all : undefined);
  if (!p) {
    const msg = { type: 'frontend/get_translations', language: haLocale.language, category: String(category) };
    if (list) msg.integration = list;
    if (configFlow !== undefined) msg.config_flow = !!configFlow;
    p = vitroCallWS(msg).then((r) => {
      const res = r && r.resources;
      if (!res || typeof res !== 'object') return;
      // A new map when anything changed: a hass handed out earlier keeps the strings it had (hass.resources).
      const changes = Object.keys(res).filter((k) => typeof res[k] === 'string' && haStrings[k] !== res[k]);
      if (!changes.length) return;
      const next = Object.assign({}, haStrings);
      for (const k of changes) next[k] = res[k];
      haStrings = next;
      stringsChanged();
    }, () => { backendAsked.delete(key); });
    backendAsked.set(key, p);
  }
  // HA's never rejects for a card: a failed request leaves the strings as they were, and is asked again next time.
  return p.then(() => hassBase.localize, () => hassBase.localize);
}
function stringsChanged() {
  hassBase.localize = makeLocalize();
  if (cardEl) feedCard();
}

// hass.services, as HA's frontend has them: read (once) when a card first reads them, then again when an integration
// registers or removes one, and after a reconnect.
let haServices = {};
let servicesAsked = false;
let servicesTimer = null;
function loadServices() {
  vitroCallWS({ type: 'get_services' }).then((r) => {
    if (!r || typeof r !== 'object') return;
    haServices = r;
    if (cardEl) feedCard();
  }, () => {});
}
function askServices() {
  if (servicesAsked) return;
  servicesAsked = true;
  // The listeners first, then the list: a service registered in between is in one or the other. A listener HA
  // refuses still leaves the list read once.
  const later = () => { clearTimeout(servicesTimer); servicesTimer = setTimeout(loadServices, 500); };
  const listen = (type) => vitroConnection.subscribeEvents(later, type).catch(() => {});
  Promise.all([listen('service_registered'), listen('service_removed')]).then(loadServices, loadServices);
}

// hass.auth's refreshAccessToken: the page asks for the token the panel holds now (the panel renews its own).
// Each request has its id, and only the reply that names it settles it: an `auth` the page gets for another reason (a
// seed queued before the request, a new token) doesn't.
const tokenWaiters = new Map();
let refreshIds = 0;
function vitroRefreshToken() {
  return new Promise((resolve) => {
    const rid = ++refreshIds;
    tokenWaiters.set(rid, resolve);
    sendBridge({ type: 'refreshToken', rid });
    setTimeout(() => {
      if (tokenWaiters.delete(rid)) resolve();
    }, QUEUED_CALL_MS);
  });
}
// One Auth for the page, as HA's client keeps one: a card that holds on to it reads the token the panel holds now.
const vitroAuth = {
  data: { get access_token() { return accessToken; }, hassUrl: location.origin },
  get accessToken() { return accessToken; },
  get expired() { return false; },
  refreshAccessToken: vitroRefreshToken,
};
function authObject() { return vitroAuth; }

// hass.user until Home Assistant says who signed in, and when it doesn't know.
const ANON_USER = { id: 'vitro', name: 'Panel', is_admin: false, is_owner: false };

const hassBase = {
  config: haConfig,
  language: haLocale.language,
  selectedLanguage: haLocale.language,
  translationMetadata: { fragments: [], translations: { [haLocale.language]: $langMeta } },
  locale: haLocale,
  loadBackendTranslation: vitroLoadBackendTranslation,
  // The panel has HA's Lovelace strings with its own (IslandStrings): every fragment is loaded.
  loadFragmentTranslation() { return Promise.resolve(hassBase.localize); },
  themes: { darkMode: ${ctx.theme.dark}, default_theme: ${JSONObject.quote(ctx.theme.name)}, default_dark_theme: null, theme: ${JSONObject.quote(ctx.theme.name)}, themes: {} },
  selectedTheme: null,
  user: ANON_USER,
  userData: {},
  systemData: {},
  panels: {},
  // HA's UI on the panel: the dashboard alone, no sidebar and no shortcuts.
  panelUrl: $panelJson,
  dockedSidebar: 'always_hidden',
  kioskMode: false,
  enableShortcuts: false,
  vibrate: true,
  suspendWhenHidden: true,
  debugConnection: false,
  auth: authObject(),
  hassUrl: (path) => path ? new URL(path, location.origin).href : location.origin,
  // HA's own call_service over the bridge: the promise settles with Home Assistant's answer.
  callService(domain, service, data, target, notifyOnError, returnResponse) {
    const msg = { type: 'call_service', domain, service, service_data: data || {} };
    if (target) msg.target = target;
    if (returnResponse) msg.return_response = true;
    return vitroCallWS(msg);
  },
  callWS(msg) { return vitroCallWS(msg); },
  sendWS(msg) { vitroCallWS(msg).catch(() => {}); },
  callApi: vitroCallApi,
  callApiRaw: vitroCallApiRaw,
  // A path on Home Assistant goes through the proxy under the capability; a full URL as it is.
  fetchWithAuth(path, init) {
    const p = typeof path === 'string' && path.startsWith('/') && !path.startsWith('//') ? VITRO_BASE + path : path;
    return fetch(p, init || {});
  },
  localize: makeLocalize(),
  formatEntityState: vitroFormatState,
  formatEntityStateToParts: vitroStateParts,
  formatEntityAttributeValue: vitroFormatAttribute,
  formatEntityAttributeValueToParts: vitroAttributeParts,
  formatEntityAttributeName: vitroAttributeName,
  formatEntityName: vitroFormatEntityName,
  connection: vitroConnection,
};
if (haUser) hassBase.user = haUser;

// A new object on every patch: Lit cards compare hass by reference to decide whether to re-render. Each hass keeps
// the registries it was made with, as HA's does: a card comparing the old one's with the new one's sees the change.
function makeHass() {
  const h = Object.assign({}, hassBase, { states: currentStates(), connected: haConnected });
  // Services and HA's strings by language (older cards read `resources`), as this hass was made.
  const services = haServices;
  Object.defineProperty(h, 'services', { enumerable: true, configurable: true, get() { askServices(); return services; } });
  const strings = haStrings;
  Object.defineProperty(h, 'resources', { enumerable: false, configurable: true, get() { return { [haLocale.language]: strings }; } });
  const snapshot = Object.assign({}, registries);
  for (const key of Object.keys(snapshot)) {
    Object.defineProperty(h, key, {
      enumerable: true,
      configurable: true,
      get() {
        askRegistries();
        return snapshot[key];
      },
    });
  }
  window.__vitroHass = h;
  return h;
}

const tag = ${JSONObject.quote(tag)};
const cfg = $cfgJson;
// hui-card's layout, which it sets on the card it makes: "grid" in a sections view's grid (IslandGrid), where a card
// such as Mushroom's fills its slot (:host([layout="grid"]) ha-card { height: 100% }).
const VITRO_LAYOUT = ${if (grid != null) "'grid'" else "null"};
// The grid gives the card's slot a fixed height (grid_options.rows), which the card may run past (vitroOverflowBottom).
let vitroSlotFixed = ${grid?.heightCss != null};
// A full-screen island: the view is the page, so its card neither runs past an end nor lies over a spill.
const VITRO_FILL = $fillViewport;
// The card's plain card_mod style when this page loads no card-mod to apply it (cardModFallback), else null.
const VITRO_CARD_MOD_STYLE = ${cardModFallback(ctx, config)?.let { JSONObject.quote(it) } ?: "null"};
let cardEl = null;

function connectBridge() {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  sock = new WebSocket(proto + '//' + location.host + VITRO_BASE + '/__vitro/ws/' + ${JSONObject.quote(slotId)});
  sock.onopen = () => {
    bridgeOpened = true;
    while (outQueue.length) sock.send(outQueue.shift().line);
    for (const entry of wsPending.values()) entry.sent = true;
    // Every subscription the page holds, on this bridge (a new one, or the one after a hand-over), once the bridge
    // says where HA's connection is (its first `conn`).
    replayOnConn = true;
    // What earlier cards spill onto the island is the bridge's to say (IslandSpill): a page handed over from an earlier
    // build drops the one that build gave it, and the new one sends its own when there is one.
    const spill = document.getElementById('vitro-spill');
    if (spill) { spill.style.backgroundImage = 'none'; spill.style.width = '0'; spill.style.height = '0'; }
    // The panel forgets how this page's card is drawn when a bridge opens: it hears it again.
    vitroCoverKey = null;
    vitroReportCover();
  };
  sock.onmessage = (ev) => {
    const lines = String(ev.data || '').split('\n').filter(Boolean);
    for (const line of lines) {
      let m;
      try { m = JSON.parse(line); } catch (e) { continue; }
      if (m.type === 'auth' && typeof m.token === 'string') {
        // The sign-in now: a reconnect may have refreshed it since the page loaded, or another account signed in.
        let changed = false;
        if (m.token !== accessToken) {
          accessToken = m.token;
          hassBase.auth = authObject();
          changed = true;
        }
        // A user not known (yet) for this sign-in: the anonymous panel, never the previous account.
        const user = (m.user && typeof m.user === 'object') ? m.user : ANON_USER;
        if (JSON.stringify(user) !== JSON.stringify(hassBase.user)) {
          hassBase.user = user;
          changed = true;
        }
        if (changed && cardEl) feedCard();
        const waiter = typeof m.rid === 'number' ? tokenWaiters.get(m.rid) : undefined;
        if (waiter) { tokenWaiters.delete(m.rid); waiter(); }
      } else if (m.type === 'conn') {
        // The panel's connection to HA went down or is back (its subscriptions start again on the panel's side).
        const up = !!m.connected;
        const epoch = typeof m.epoch === 'number' ? m.epoch : connEpoch;
        if (replayOnConn) {
          replayOnConn = false;
          // HA's connection changed while this page had no bridge: as HA's client, a subscription that started and
          // doesn't resubscribe ended with it (the panel ended its side then). The others are asked for again.
          const changedMeanwhile = connEpoch !== null && epoch !== connEpoch;
          for (const [sid, entry] of Array.from(pageSubs)) {
            if ((changedMeanwhile || !up) && entry.acked && !entry.resubscribe) { pageSubs.delete(sid); continue; }
            sendIfOpen(subscribeLine(sid, entry));
          }
        }
        connEpoch = epoch;
        if (up !== haConnected) {
          haConnected = up;
          // HA's client asks a subscription's preCheck again before it resubscribes: one that says no now ends.
          connGeneration++;
          // The answer of this reconnect's check only: an earlier one that settles late changes nothing.
          if (up) for (const [sid, entry] of Array.from(pageSubs)) {
            if (!entry.preCheck) continue;
            const gen = connGeneration;
            Promise.resolve().then(() => entry.preCheck()).then((ok) => {
              if (ok || gen !== connGeneration || pageSubs.get(sid) !== entry) return;
              pageSubs.delete(sid);
              sendIfOpen({ type: 'unsubscribe', sid });
              // Never started: the card's subscribeMessage fails, as HA's does when its pre-check says no.
              if (!entry.acked) entry.reject(new Error('Pre-check failed'));
            }, () => {});
          }
          fireConn(up ? 'ready' : 'disconnected');
          if (up && servicesAsked) loadServices();
          if (cardEl) feedCard();
        }
      } else if (m.type === 'subAck') {
        const entry = pageSubs.get(m.sid);
        if (entry && !entry.acked) { entry.acked = true; entry.resolve(); }
      } else if (m.type === 'subEvent') {
        const entry = pageSubs.get(m.sid);
        // A callback that throws is the card's error (the page's error handler hears it); the next lines still run.
        if (entry) { try { entry.callback(m.event); } catch (e) { setTimeout(() => { throw e; }, 0); } }
      } else if (m.type === 'subError') {
        const entry = pageSubs.get(m.sid);
        if (entry) {
          pageSubs.delete(m.sid);
          if (!entry.acked) entry.reject(m.error || { code: 'unknown_error', message: 'Subscription failed' });
        }
      } else if (m.type === 'subEnd') {
        // Not resubscribed after a reconnect, as in HA's client: it just ends.
        pageSubs.delete(m.sid);
      } else if (m.type === 'theme') {
        // The card's theme now (a theme change kept this page): its variables, and hass.themes for the card.
        const style = document.getElementById('vitro-theme');
        if (style && typeof m.css === 'string') style.textContent = m.css;
        hassBase.themes = Object.assign({}, hassBase.themes, { darkMode: !!m.dark, default_theme: String(m.name || '') });
        vitroStackKeep = m.stack && typeof m.stack === 'object' ? m.stack : null;
        if (cardEl) { feedCard(); vitroStackStyleCard(cardEl); }
        // A theme after the first: HA's themes_updated for whoever listens (card-mod restyles from its themes).
        if (vitroThemeSeen) {
          const event = { event_type: 'themes_updated', data: {}, origin: 'LOCAL', time_fired: new Date().toISOString(), context: { id: '', parent_id: null, user_id: null } };
          vitroThemeListeners.forEach((cb) => setTimeout(() => cb(event), 0));
        }
        vitroThemeSeen = true;
      } else if (m.type === 'backdrop') {
        // Where the island sits on the view's background, which the page paints itself (themeCss): its offset and the
        // view's size, CSS px.
        const root = document.documentElement.style;
        for (const k of ['x', 'y', 'w', 'h']) {
          const v = Number(m[k]);
          if (Number.isFinite(v)) root.setProperty('--vitro-backdrop-' + k, v + 'px');
        }
      } else if (m.type === 'spill') {
        // What the cards before this island spill onto it (IslandSpill), the island's size: under the card, over the
        // backdrop. No url: none.
        // It covers the part of the island at x, y (CSS px from its corner) that the spill can show in.
        const el = document.getElementById('vitro-spill');
        const w = Number(m.w), h = Number(m.h);
        const x = Number(m.x) || 0, y = Number(m.y) || 0;
        const ok = typeof m.url === 'string' && m.url.startsWith('data:image/png;base64,') && w > 0 && h > 0;
        if (el) {
          el.style.backgroundImage = ok ? 'url("' + m.url + '")' : 'none';
          el.style.left = ok ? x + 'px' : '0';
          el.style.top = ok ? y + 'px' : '0';
          el.style.width = ok ? w + 'px' : '0';
          el.style.height = ok ? h + 'px' : '0';
        }
      } else if (m.type === 'overflow') {
        // How far the panel's view of this page reaches past the card's end (vitroOverflowGiven): the card is the
        // viewport's width less it.
        const mount = document.getElementById('mount');
        if (mount) vitroOverflowGiven(mount, m.end);
      } else if (m.type === 'trim') {
        // How much narrower than the island's whole device px the card's cell is on HA's page (vitroTrimGiven).
        const mount = document.getElementById('mount');
        if (mount) vitroTrimGiven(mount, m.trim);
      } else if (m.type === 'viewport') {
        // The dashboard's window changed size (a rotation, a multi-window resize): the media queries answer for it again.
        if (typeof window.__vitroViewportResize === 'function') window.__vitroViewportResize(Number(m.width), Number(m.height));
      } else if (m.type === 'minContent') {
        // A container sizes a grid column by the card's min-content (layout-card's `1fr`): each resize reports it.
        wantMinContent = true;
        // Every request gets an answer, an unchanged one too: the card asking may be a new build of this one.
        if (resizeNow) resizeNow(true);
      } else if (m.type === 'grid') {
        // The card's slot in the sections grid (hui-grid-section's fit-rows height), which the card fills: it follows
        // what the card answered to getGridOptions. Null: the row is as tall as the card.
        const mount = document.getElementById('mount');
        const h = Number(m.height);
        if (mount) {
          vitroSlotFixed = m.height !== null && Number.isFinite(h) && h >= 0;
          mount.style.height = vitroSlotFixed ? h + 'px' : 'auto';
          // body fills the viewport, which reaches as far below as the card runs (vitroOverflowBottom), or clips it.
          if (!VITRO_FILL && document.documentElement && document.documentElement.classList) document.documentElement.classList.toggle('vitro-slot-fixed', vitroSlotFixed);
          vitroSlotVar(mount, '--row-size', m.rowSize);
          vitroSlotVar(mount, '--column-size', m.columns);
        }
      } else if (m.type === 'config' && m.config && typeof m.config === 'object') {
        // HA's config as the panel has it now (a page made before it arrived had none): hass.config follows it.
        haConfig = m.config;
        hassBase.config = haConfig;
        if (Object.keys(haConfig).length) configArrived();
        if (cardEl) feedCard();
      } else if (m.type === 'snapshot' && m.states) {
        // A (re)connect: the whole store, replacing what the island had. Not `complete` while HA hasn't answered for
        // the card's entities yet: the card isn't made with states the store doesn't have yet, and the panel sends
        // the whole store again once HA's answer is in.
        for (const id of Object.keys(rawStates)) delete rawStates[id];
        Object.assign(rawStates, m.states);
        const stateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
        for (const id of Object.keys(stateIcons)) delete stateIcons[id];
        for (const id of Object.keys(m.icons || {})) {
          if (m.icons[id] && m.states[id]) stateIcons[id] = { icon: m.icons[id], state: m.states[id].state };
        }
        statesView = null;
        if (m.complete !== false) statesArrived();
        if (cardEl) feedCard();
      } else if (m.type === 'patch' && m.states) {
        for (const id of Object.keys(m.states)) {
          if (m.states[id] === null) delete rawStates[id];
          else rawStates[id] = m.states[id];
        }
        const stateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
        if (m.icons) for (const id of Object.keys(m.icons)) {
          if (m.icons[id] && m.states[id]) stateIcons[id] = { icon: m.icons[id], state: m.states[id].state };
          else delete stateIcons[id];
        }
        statesView = null;
        if (cardEl) feedCard();
      } else if (m.type === 'registries' && m.registries) {
        // New objects every time: Lit cards compare them by reference.
        for (const key of Object.keys(registries)) registries[key] = m.registries[key] || {};
        registriesIn = true;
        if (cardEl) feedCard();
      } else if (m.type === 'wsReply') {
        const entry = wsPending.get(m.id);
        if (!entry) continue;
        wsPending.delete(m.id);
        if (m.ok) entry.resolve(m.result);
        else entry.reject(m.error || new Error('callWS failed'));
      }
    }
  };
  sock.onclose = () => {
    // A call that went out on this socket gets no answer now: reject it (never resend, HA may have run it).
    for (const [id, entry] of wsPending) {
      if (entry.sent) { wsPending.delete(id); entry.reject(new Error('Connection lost')); }
    }
    // A bridge that was open closes when the card hands this page to its next build: connect again at once. One
    // that never opened waits.
    const quick = bridgeOpened;
    bridgeOpened = false;
    setTimeout(retryBridge, quick ? 50 : 1500);
  };
}

// Connects again unless the slot is gone: a closed island's page stops here instead of retrying for good.
function retryBridge() {
  fetch(VITRO_BASE + '/__vitro/ws/' + ${JSONObject.quote(slotId)}, { cache: 'no-store' }).then(
    (r) => { if (r.status !== 404) connectBridge(); },
    () => setTimeout(retryBridge, 1500),
  );
}

// The safety net for what an island page lacks that no list names: a card that throws a TypeError (what a missing
// `hass` member, or a missing method of an HA element, throws) and has drawn nothing after a grace goes to HA's
// frontend (cardBroken) instead of staying an empty card. The member it stopped on goes to the log.
const BROKEN_GRACE_MS = 1500;
let brokenSent = false;
let brokenTimer = null;
function vitroMissingMember(err) {
  if (!err || !(err instanceof TypeError || err.name === 'TypeError')) return null;
  const msg = String(err.message || '');
  const m = msg.match(/([\w$.]+) is not a function/) || msg.match(/([\w$.]+) is (?:undefined|null)\b/) ||
    msg.match(/reading '([^']+)'/) || msg.match(/([\w$.]+) is not iterable/);
  if (!m) return '';
  const parts = m[1].split('.');
  return parts[parts.length - 1];
}
// The card drew nothing: it isn't in the page, or it takes no room. The card, not #mount, which a full-viewport
// island holds at the screen's height even when it's empty.
// What the card drew: its own box, or its content's (a custom element is inline unless it says otherwise, and an
// inline host around a block card measures nothing).
// What the card drew, never its host's own box: a host can have a height of its own (`:host { height }`) before its
// content exists. Drawn means an element inside it takes room, or it shows text (the host then holds it).
function vitroCardBlank() {
  if (!cardEl || !cardEl.isConnected) return true;
  const content = (cardEl.shadowRoot ? Array.from(cardEl.shadowRoot.children || []) : []).concat(Array.from(cardEl.children || []));
  const room = (el) => el && el.localName !== 'style' && el.getBoundingClientRect && Math.ceil(el.getBoundingClientRect().height || 0) > 0;
  if (content.some(room)) return false;
  const text = ((cardEl.shadowRoot && cardEl.shadowRoot.textContent) || '') + (cardEl.textContent || '');
  return !(text.trim() && room(cardEl));
}
// Every update failing on the same missing member: the card shows what it drew before (HA's "Entity not found" from
// a first render, say), never what it should. Handed over too, drawn or not. Counted per update the page gives the
// card (feedCard): the same named member failing in BROKEN_REPEATS updates in a row. Other errors, or an update with
// none, start the count again; an unnamed TypeError only counts for the blank-card grace above.
const BROKEN_REPEATS = 3;
let cardUpdate = 0;
let streakMember = null;
let streakUpdates = new Set();
let threwThisUpdate = false;
function feedCard() {
  // The update before this one ran without failing: the card works, whatever it threw earlier.
  if (cardUpdate > 0 && !threwThisUpdate) { streakMember = null; streakUpdates = new Set(); }
  cardUpdate += 1;
  threwThisUpdate = false;
  cardEl.hass = makeHass();
  vitroStackRefresh();
  // A new state can change the card's min-content (a longer state line), how far it runs past its end (a longer
  // forecast temperature) or its card's fill, without resizing #mount: read once the card has drawn it.
  vitroAfterUpdate();
  // HA's grid section asks the card again each time it draws (a new hass included): its answer may follow the state.
  if (cardSettled) vitroReportGrid(cardEl);
}
function vitroOnCardThrow(err) {
  if (brokenSent || !cardEl) return;
  const member = vitroMissingMember(err);
  if (member === null) return;
  if (member) {
    threwThisUpdate = true;
    if (member !== streakMember) { streakMember = member; streakUpdates = new Set(); }
    streakUpdates.add(cardUpdate);
    if (streakUpdates.size >= BROKEN_REPEATS) {
      brokenSent = true;
      if (brokenTimer) { clearTimeout(brokenTimer); brokenTimer = null; }
      sendBridge({ type: 'cardBroken', member });
      return;
    }
  }
  if (brokenTimer) return;
  brokenTimer = setTimeout(() => {
    brokenTimer = null;
    if (brokenSent || !vitroCardBlank()) return;
    brokenSent = true;
    sendBridge({ type: 'cardBroken', member });
  }, BROKEN_GRACE_MS);
}
window.addEventListener('error', (ev) => vitroOnCardThrow(ev && ev.error));
window.addEventListener('unhandledrejection', (ev) => vitroOnCardThrow(ev && ev.reason));

// The first states and config from the panel: the card is made once they're here, as HA's frontend draws a card
// once hass has them. A card that drew first with no states would show HA's "Entity not found" for every entity.
let statesIn = false;
let statesWaiters = [];
function statesArrived() { statesIn = true; statesWaiters.splice(0).forEach((done) => done()); }
let configIn = Object.keys(haConfig || {}).length > 0;
let configWaiters = [];
function configArrived() { configIn = true; configWaiters.splice(0).forEach((done) => done()); }
const untilStates = () => (statesIn ? Promise.resolve() : new Promise((done) => statesWaiters.push(done)));
const untilConfig = () => (configIn ? Promise.resolve() : new Promise((done) => configWaiters.push(done)));
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
// How long the page waits for its states before it says so (it keeps waiting), and for HA's config.
const STATES_NOTICE_MS = 8000;
const CONFIG_WAIT_MS = 3000;

// An honest notice in the card's place while the panel's states don't reach it: never a blank card, never a card
// drawn with no states. HA's own words for it when the page has them.
function showWaiting() {
  const note = document.createElement('ha-card');
  note.className = 'vitro-fallback';
  note.id = 'vitro-waiting';
  note.setAttribute('role', 'status');
  note.textContent = vitroLocalize('ui.notification_toast.connection_lost') || 'Connection lost. Reconnecting…';
  document.getElementById('mount').appendChild(note);
  vitroIslandState.waiting = true;
}

async function boot() {
  connectBridge();
  // The card's script, and HA's strings for its localize (a card reads them on its first render).
  try { await Promise.race([Promise.all([customElements.whenDefined(tag), stringsReady]), new Promise(r => setTimeout(r, 4000))]); } catch (e) {}
  // HA's createCardElement: a custom element that isn't defined in time, or a setConfig that throws, is HA's error
  // card ("Custom element doesn't exist: <tag>.", or what setConfig threw). The island says so, and its card becomes
  // that error card natively, instead of an empty page (#885: a card type its script no longer defines).
  // A script that is only slow (a cold cache, a big bundle) still defines it: as HA's createCardElement, the page
  // keeps waiting, and the card is made when it arrives (HA's ll-rebuild). The panel shows HA's error card meanwhile
  // (`waiting`) and decides how long it keeps the page for it.
  if (!customElements.get(tag)) {
    sendBridge({ type: 'cardError', message: "Custom element doesn't exist: " + tag + '.', waiting: true });
    await customElements.whenDefined(tag);
    sendBridge({ type: 'cardDefined' });
  }
  if (!statesIn) {
    const shown = await Promise.race([untilStates().then(() => true), sleep(STATES_NOTICE_MS).then(() => false)]);
    if (!shown) {
      showWaiting();
      wireResize();
      await untilStates();
      const note = document.getElementById('vitro-waiting');
      if (note) note.remove();
      vitroIslandState.waiting = false;
    }
  }
  await Promise.race([untilConfig(), sleep(CONFIG_WAIT_MS)]);
  const el = document.createElement(tag);
  try {
    if (typeof el.setConfig === 'function') el.setConfig(cfg);
  } catch (e) {
    vitroIslandState.error = true;
    sendBridge({ type: 'cardError', message: String((e && e.message) || e) });
    return;
  }
  if (VITRO_LAYOUT) el.layout = VITRO_LAYOUT;
  // The island's own card, which HA's page holds in a hui-card: card-mod styles it as hui-card's patch does
  // (vitroCardModHook), never from its ha-card (the ha-card shim above).
  el.__vitroIslandCard = true;
  cardEl = el;
  feedCard();
  document.getElementById('mount').appendChild(cardEl);
  wireEvents();
  if (!resizeWired) wireResize();
  settleCard(cardEl);
  vitroStackStyleCard(cardEl);
  vitroCardModHook(cardEl);
  vitroCardModFallback(cardEl);
  // HA's own elements the card draws with that this page lacks (frontend-watch.js): its view goes to HA's frontend.
  vitroWatchFrontend(cardEl, { report: (tags, cards) => { vitroIslandState.needsFrontend = true; sendBridge({ type: 'needsFrontend', tags, cards }); } });
}

function moreInfo(id) {
  if (id) sendBridge({ type: 'moreInfo', entity_id: id });
}

function navigateTo(path, replace) {
  // Never the island's own address: only a dashboard path a card navigated to, or an outside page's full URL, which
  // Vitro opens as a page (never in this island's own window). `replace`: HA's navigate(path, {replace: true}).
  if (path && typeof path === 'string' && !path.startsWith('/__vitro/')) sendBridge({ type: 'navigate', path, replace: replace === true });
}

// A link the card's user tapped: the island's window never leaves the card for it. One to another site goes to
// Vitro whole (it shows the page as it is); one on this page's origin is a path on Home Assistant, as on HA's page.
function linkTarget(ev) {
  const path = ev && typeof ev.composedPath === 'function' ? ev.composedPath() : [];
  for (const el of path) {
    if (!el || String(el.localName || '').toLowerCase() !== 'a' || !el.href) continue;
    let u;
    try { u = new URL(String(el.href), location.href); } catch (e) { return null; }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return null;
    // A fragment of this very document (a card's own table of contents): the browser scrolls to it, as on HA's page.
    if (u.origin === location.origin && u.pathname === location.pathname && u.search === location.search && u.hash) return null;
    return u.origin === location.origin ? vitroHaPath(u.pathname) + u.search + u.hash : u.href;
  }
  return null;
}

// HA's handleAction for a `hass-action` event: the card says which gesture, its config says what it does.
function runAction(config, gesture) {
  if (!config) return;
  const action = config[(gesture || 'tap') + '_action'] || (gesture === 'tap' || !gesture ? { action: 'more-info' } : null);
  if (!action) return;
  const entity = action.entity || config.entity;
  // A confirmation is asked natively, as for native cards: Cancel sends nothing.
  if (action.confirmation && action.action !== 'none') {
    sendBridge({ type: 'action', action, entity: entity || '' });
    return;
  }
  switch (action.action) {
    case 'more-info': moreInfo(entity); break;
    case 'navigate': navigateTo(action.navigation_path, action.navigation_replace === true); break;
    case 'toggle': if (entity) hassBase.callService('homeassistant', 'toggle', { entity_id: entity }); break;
    case 'call-service':
    case 'perform-action': {
      const svc = String(action.perform_action || action.service || '');
      const dot = svc.indexOf('.');
      if (dot > 0) hassBase.callService(svc.slice(0, dot), svc.slice(dot + 1), action.data || action.service_data, action.target);
      break;
    }
    // Opened as a native card's `url` action opens it (the panel's page, with back), never in this card's own page.
    case 'url': if (action.url_path) sendBridge({ type: 'action', action, entity: entity || '' }); break;
    default: break;
  }
}

function wireEvents() {
  // HA's fireEvent bubbles and is composed, so window hears what any card or nested card sends.
  window.addEventListener('hass-more-info', (ev) => {
    const id = ev && ev.detail && ev.detail.entityId;
    if (id) sendBridge({ type: 'moreInfo', entity_id: id });
  });
  window.addEventListener('hass-action', (ev) => {
    const d = (ev && ev.detail) || {};
    runAction(d.config, d.action);
  });
  // HA's navigate(): history.pushState (replaceState with `replace`), then `location-changed` on window.
  window.addEventListener('location-changed', (ev) => {
    const p = (ev && ev.detail && ev.detail.path) || (vitroHaPath(location.pathname) + location.search);
    // The page keeps its own address: the one its requests name as their Referer, which holds the capability.
    if (location.pathname + location.search !== VITRO_PAGE) {
      try { history.replaceState(history.state, '', VITRO_PAGE); } catch (e) {}
    }
    navigateTo(vitroHaPath(p), Boolean(ev && ev.detail && ev.detail.replace));
  });
  window.addEventListener('hass-navigate', (ev) => {
    const p = ev && ev.detail && ev.detail.path;
    navigateTo(p);
  });
  // After the card's own handlers: a link the card handles itself (preventDefault) stays the card's.
  window.addEventListener('click', (ev) => {
    if (!ev || ev.defaultPrevented || ev.button > 0) return;
    const target = linkTarget(ev);
    if (!target) return;
    ev.preventDefault();
    navigateTo(target);
  });
}

// How far the card runs past its end, which the island's view then reaches (#1296: HA's ha-card doesn't clip).
$ISLAND_OVERFLOW_JS
let resizeWired = false;
// Whether the panel sizes a grid column by the card's min-content ('minContent': a layout-card grid's `1fr`).
let wantMinContent = false;
// The card's min-content width in CSS px: #mount (a block, `width: 100%`) at `width: min-content` for one synchronous
// layout, then back, so nothing paints at that width and no ResizeObserver sees it. It's what a CSS grid track sized
// `1fr` (`minmax(auto, 1fr)`) or `auto` never goes below: the grid item's automatic minimum (CSS Grid 1, 6.6), its
// min-content contribution. To a hundredth of a CSS px, rounded up.
function vitroMinContentWidth(mount) {
  const prev = mount.style.width;
  mount.style.width = 'min-content';
  const w = mount.getBoundingClientRect().width || 0;
  mount.style.width = prev;
  return Math.max(0, Math.ceil(w * 100) / 100);
}
// After the card drew an update (its updateComplete, then the next frame, when its DOM is the new one's and the layout
// is the frame's own): its sizes when the panel wants them (a min-content, or an inline card that may run past its
// end), and how its card is drawn (vitroReportCover). One per frame, however many updates came; one that came after
// the read is read again.
let afterUpdatePending = false;
function vitroAfterUpdate() {
  if (afterUpdatePending || !cardEl) return;
  afterUpdatePending = true;
  const el = cardEl;
  const seen = cardUpdate;
  const done = el.updateComplete && typeof el.updateComplete.then === 'function' ? el.updateComplete : null;
  Promise.resolve(done).catch(() => {}).then(() => vitroNextFrame(() => {
    afterUpdatePending = false;
    if (el !== cardEl) return;
    if (resizeMeasure && (wantMinContent || !VITRO_FILL)) resizeMeasure();
    vitroReportCover();
    if (cardUpdate !== seen) vitroAfterUpdate();
  }));
}
function vitroNextFrame(fn) {
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(() => fn());
  else setTimeout(fn, 16);
}
// Where the page's own card is opaque, which the panel draws the spill only round (IslandSpill): HA paints the card's
// ha-card over what an earlier card spilled, so under an opaque one the spill shows only at its rounded corners and
// outside its box. Only a box the page is sure of: one solid opaque color clipped to its border box, no image, no
// transform, clip or mask, and nothing translucent on its way up. Anything else says none, and the panel draws the
// whole spill. Sent when it changes, once the card has drawn.
const VITRO_COVER_RECHECK_MS = [500, 1500, 4000];
let vitroCoverKey = null;
function vitroOpaqueColor(c) {
  const m = /^rgba?\(\s*[\d.]+\s*,\s*[\d.]+\s*,\s*[\d.]+\s*(?:,\s*([\d.]+)\s*)?\)${'$'}/.exec(String(c || ''));
  return !!m && (m[1] === undefined || Number(m[1]) >= 1);
}
function vitroRadius(v) {
  let r = 0;
  for (const part of String(v || '0px').trim().split(/\s+/)) {
    if (part === '0') continue;
    if (!/^[\d.]+px${'$'}/.test(part)) return -1;
    r = Math.max(r, parseFloat(part));
  }
  return r;
}
function vitroCoverOf(el) {
  if (!el || typeof getComputedStyle !== 'function') return null;
  const card = el.shadowRoot ? el.shadowRoot.querySelector('ha-card') : null;
  if (!card || typeof card.getBoundingClientRect !== 'function') return null;
  for (let n = card; n && n !== document.documentElement; n = n.parentNode || n.host) {
    if (n.nodeType !== 1) continue;
    const s = getComputedStyle(n);
    if (!s || Number(s.opacity) < 1 || s.visibility !== 'visible') return null;
    if ((s.filter && s.filter !== 'none') || (s.mixBlendMode && s.mixBlendMode !== 'normal')) return null;
  }
  const s = getComputedStyle(card);
  if (!vitroOpaqueColor(s.backgroundColor) || s.backgroundImage !== 'none') return null;
  if ((s.backgroundClip && s.backgroundClip !== 'border-box') || (s.transform && s.transform !== 'none')) return null;
  if ((s.clipPath && s.clipPath !== 'none') || (s.maskImage && s.maskImage !== 'none')) return null;
  const radii = [s.borderTopLeftRadius, s.borderTopRightRadius, s.borderBottomRightRadius, s.borderBottomLeftRadius].map(vitroRadius);
  if (radii.some((r) => r < 0)) return null;
  const b = card.getBoundingClientRect();
  if (!(b.width > 0 && b.height > 0)) return null;
  const k = (v) => Math.round(v * 1000) / 1000;
  return { x: k(b.left), y: k(b.top), w: k(b.width), h: k(b.height), r: radii.map(k) };
}
function vitroReportCover() {
  if (VITRO_FILL || !cardEl || !cardSettled) return;
  let c = null;
  try { c = vitroCoverOf(cardEl); } catch (e) { c = null; }
  const key = c ? [c.x, c.y, c.w, c.h].concat(c.r).join(',') : '';
  if (key === vitroCoverKey) return;
  vitroCoverKey = key;
  sendBridge(c ? Object.assign({ type: 'cover' }, c) : { type: 'cover' });
}
// What the resize observer watches of the card besides #mount: its element, its ha-card and that card's element children
// (or its shadow root's, with no ha-card), where a part that draws late (a chart's legend) grows. At most 32 children.
function vitroCardBoxes(el) {
  if (!el || el.nodeType !== 1) return [];
  const boxes = [el];
  const root = el.shadowRoot;
  const card = root && typeof root.querySelector === 'function' ? root.querySelector('ha-card') : null;
  if (card) boxes.push(card);
  const holder = card || root;
  const kids = holder && holder.children ? Array.from(holder.children).slice(0, 32) : [];
  for (const k of kids) if (k && k.nodeType === 1) boxes.push(k);
  return boxes;
}
let watchCard = () => {};
function wireResize() {
  resizeWired = true;
  const mount = document.getElementById('mount');
  let timer = null;
  let lastH = -1;
  let lastMin = -1;
  let lastEnd = 0;
  let lastBottom = 0;
  const reportSize = () => {
    timer = null;
    // To a hundredth of a CSS px: the panel rounds it to its own pixels, as the browser places what comes under it.
    const h = Math.max(0, Math.ceil((mount.getBoundingClientRect().height || 0) * 100) / 100);
    // 0 px before the card's first render is a card that hasn't drawn yet: reporting it would collapse the island
    // and flash. After it, 0 px is a card that draws nothing (a wrapper with no match), which HA gives no height.
    if (h === 0 && !cardSettled) return;
    watchCard();
    const minW = wantMinContent ? vitroMinContentWidth(mount) : -1;
    // Read after the height: the layout is clean by then, so it costs no second one. The page's direction is its
    // language's (`<html dir>`).
    const end = VITRO_FILL ? 0 : vitroOverflowEnd(mount, document.dir);
    // How far it runs past the bottom of a fixed grid slot: the panel's view of the page reaches that far below it.
    const bottom = VITRO_FILL ? 0 : vitroOverflowBottom(mount, VITRO_LAYOUT === 'grid' && vitroSlotFixed);
    // Its card's box changes with the island's, with no update to draw (a rotation, a slot that narrows, a reflow):
    // the panel hears where it is opaque now, or it leaves out the spill where a larger box no longer covers.
    vitroReportCover();
    if (h === lastH && minW === lastMin && end === lastEnd && bottom === lastBottom) return;
    const msg = minW >= 0 ? { type: 'resize', height: h, minWidth: minW } : { type: 'resize', height: h };
    if (end !== lastEnd) {
      // The panel resizes the view for it: the card keeps its width until the panel's answer ('overflow').
      vitroPinMount(mount);
      msg.overflowPinned = true;
    }
    lastH = h;
    lastMin = minW;
    lastEnd = end;
    lastBottom = bottom;
    msg.overflowEnd = end;
    msg.overflowBottom = bottom;
    sendBridge(msg);
  };
  const scheduleResize = () => {
    if (timer) clearTimeout(timer);
    timer = setTimeout(reportSize, 50);
  };
  const observer = window.ResizeObserver ? new ResizeObserver(() => scheduleResize()) : null;
  if (observer) observer.observe(mount);
  // The card's own boxes too (vitroCardBoxes), kept current at each report: a fixed slot's #mount never resizes, so
  // content that grows late inside the card (a chart's legend after the settle's last recheck) was measured only on
  // the card's next update.
  let observed = [];
  watchCard = () => {
    if (!observer || VITRO_FILL) return;
    const now = vitroCardBoxes(cardEl);
    for (const b of observed) if (!now.includes(b) && typeof observer.unobserve === 'function') observer.unobserve(b);
    for (const b of now) if (!observed.includes(b)) observer.observe(b);
    observed = now;
  };
  // force: report even what's unchanged (a minContent request).
  resizeNow = (force) => {
    if (force === true) lastMin = -2;
    scheduleResize();
  };
  // Now, in place of a scheduled report: the card has drawn its update (vitroAfterUpdate).
  resizeMeasure = () => {
    if (timer) { clearTimeout(timer); timer = null; }
    reportSize();
  };
  scheduleResize();
  // A web font that arrives after the first report (Inter, which a Glass theme names) changes the widths of the card's
  // text, so its min-content, though #mount doesn't resize: the panel sized a layout-card's `1fr` column by Roboto's
  // narrower measure, 7 css px under HA's for Mushroom's lock card ("Front Door Lock": Inter 108 px, Roboto about 100).
  // `loadingdone` fires for every batch that finishes, and `ready` covers the ones already under way.
  if (document.fonts) {
    const fontsMoved = () => { if (resizeNow) resizeNow(true); };
    if (document.fonts.addEventListener) document.fonts.addEventListener('loadingdone', fontsMoved);
    if (document.fonts.ready && document.fonts.ready.then) document.fonts.ready.then(fontsMoved);
  }
}
// stack-in-card 0.2.0's style on each card it holds (its _updateChildren and _updateStyle), when this island is one
// of them (the panel's `stack` in its theme message, null otherwise): inline on the card's ha-card, `box-shadow:
// none` and `border-radius: 0` once the card has rendered, and `background: transparent` half a second later (unless
// a `keep` option or the card's `--keep-background: true` says otherwise). Inline, so card_mod's own sheet can't bring
// them back, as in HA. A card that holds its cards in a #root or #card (a stack of its own) gets it on each of them.
let vitroStackKeep = null;
// Each element stack-in-card's style is on, with its own inline values from before: they come back when the style
// changes or goes. An element the card dropped from the page is forgotten.
const vitroStackStyled = new Map();
// Saved and put back as longhands: a shorthand reads empty when only some of its longhands are set (an element's own
// `margin-top` alone), and putting that back would drop them.
const VITRO_STACK_PROPS = [
  'box-shadow',
  'background-color', 'background-image', 'background-position-x', 'background-position-y', 'background-size',
  'background-repeat', 'background-attachment', 'background-origin', 'background-clip',
  'border-top-left-radius', 'border-top-right-radius', 'border-bottom-right-radius', 'border-bottom-left-radius',
  'margin-top', 'margin-right', 'margin-bottom', 'margin-left',
];
function vitroStackRemember(e) {
  if (!vitroStackStyled.has(e)) vitroStackStyled.set(e, VITRO_STACK_PROPS.map((p) => [p, e.style.getPropertyValue(p), e.style.getPropertyPriority(p)]));
}
function vitroStackRestore() {
  vitroStackStyled.forEach((saved, e) => {
    for (const [p, v, priority] of saved) { if (v) e.style.setProperty(p, v, priority); else e.style.removeProperty(p); }
  });
  vitroStackStyled.clear();
}
function vitroStackPrune() {
  vitroStackStyled.forEach((_, e) => { if (!e.isConnected) vitroStackStyled.delete(e); });
}
function vitroStackStyleOne(e, withBg) {
  if (!e || !e.style) return;
  vitroStackRemember(e);
  const keep = vitroStackKeep || {};
  if (!keep.box_shadow) e.style.boxShadow = 'none';
  if (!keep.background && withBg && getComputedStyle(e).getPropertyValue('--keep-background').trim() !== 'true') e.style.background = 'transparent';
  if (!keep.border_radius) e.style.borderRadius = '0';
}
function vitroStackChildren(e, withBg, depth) {
  if (!e || depth > 8) return;
  const visit = (root) => root.childNodes.forEach((c) => {
    if (c.tagName === 'STACK-IN-CARD') return;
    if (c.style && !(vitroStackKeep && vitroStackKeep.margin)) { vitroStackRemember(c); c.style.margin = '0px'; }
    vitroStackWait(c, withBg, depth + 1);
  });
  if (e.shadowRoot) {
    const card = e.shadowRoot.querySelector('ha-card');
    if (card) { vitroStackStyleOne(card, withBg); return; }
    const root = e.shadowRoot.getElementById('root') || e.shadowRoot.getElementById('card');
    if (root) visit(root);
  } else {
    if (typeof e.querySelector === 'function') { const card = e.querySelector('ha-card'); if (card) vitroStackStyleOne(card, withBg); }
    if (e.childNodes) visit(e);
  }
}
// Bumped whenever the stack's style is put back (other options, or no stack): a walk still waiting on a card's
// update from before then styles nothing.
let vitroStackGen = 0;
function vitroStackWait(e, withBg, depth) {
  const gen = vitroStackGen;
  const done = e && e.updateComplete && typeof e.updateComplete.then === 'function' ? e.updateComplete : Promise.resolve();
  Promise.resolve(done).catch(() => {}).then(() => {
    if (gen !== vitroStackGen || !vitroStackKeep) return;
    vitroStackChildren(e, withBg, depth || 0);
  });
}
// The `keep` options and the card the style was last put on: the same again (a theme message that changed nothing
// about the stack) only refreshes it, with no half second of the card's own background.
let vitroStackAppliedKey = null;
let vitroStackAppliedEl = null;
let vitroStackBg = false;
function vitroStackStyleCard(el) {
  if (!el) return;
  const key = vitroStackKeep ? JSON.stringify(vitroStackKeep) : null;
  if (key === vitroStackAppliedKey && el === vitroStackAppliedEl) { vitroStackRefresh(); return; }
  // Other options, or no longer a stack's card (a page handed to another build): the card's own look back first,
  // and no walk still waiting styles it again.
  vitroStackGen += 1;
  vitroStackRestore();
  vitroStackBg = false;
  vitroStackAppliedKey = key;
  vitroStackAppliedEl = el;
  if (!vitroStackKeep) return;
  vitroStackWait(el, false, 0);
  setTimeout(() => {
    if (!vitroStackKeep || cardEl !== el || vitroStackAppliedKey !== key) return;
    vitroStackBg = true;
    vitroStackWait(el, true, 0);
    // Its card's fill is transparent now: the panel hears it (vitroReportCover) once it is drawn.
    vitroAfterUpdate();
  }, 500);
}
// The style again after each update the card gets (a card may draw a new ha-card), once per update, after it renders.
let vitroStackQueued = false;
function vitroStackRefresh() {
  if (!vitroStackKeep || !cardEl || vitroStackQueued) return;
  vitroStackQueued = true;
  const el = cardEl;
  Promise.resolve().then(() => {
    vitroStackQueued = false;
    if (!vitroStackKeep || cardEl !== el) return;
    vitroStackPrune();
    vitroStackWait(el, vitroStackBg, 0);
  });
}
// How card-mod styles the island's own card, as HA's hui-card patch has it (patch/hui-card.ts, `_add_card_mod`): the
// card's card_mod applied on the card itself, into its shadow root, once card-mod is defined, whenever card-mod's
// script arrived. On HA's page that is the only way a dashboard card is styled: card-mod's ha-card patch returns for a
// card in a hui-card (the ha-card shim above leaves this card to it, as `__vitroIslandCard`).
function vitroCardModHook(el) {
  customElements.whenDefined('card-mod').then(() => setTimeout(() => {
    if (cardEl !== el || (el._cardMod && el._cardMod.length)) return;
    const CardMod = customElements.get('card-mod');
    const apply = CardMod && CardMod.applyToElement;
    if (typeof apply !== 'function') return;
    const cls = 'type-' + String(cfg.type || '').replace(':', '-');
    try { Promise.resolve(apply(el, 'card', cfg.card_mod, { config: cfg }, true, cls)).catch(() => {}).then(() => vitroAfterUpdate()); } catch (e) {}
  }, 0));
}
// The card's plain card_mod style without card-mod in the page (VITRO_CARD_MOD_STYLE): a <style> in the card's shadow
// root, where card-mod puts a plain style, so `ha-card { ... }` reaches the card's own ha-card past its :host rules
// and `:host` the card (#1042). A card without a shadow root gets it in the page's head.
function vitroCardModFallback(el) {
  if (!VITRO_CARD_MOD_STYLE) return;
  const put = () => {
    if (cardEl !== el || el.__vitroCardModStyle) return;
    const root = el.shadowRoot || document.head;
    const style = document.createElement('style');
    style.textContent = VITRO_CARD_MOD_STYLE;
    root.appendChild(style);
    el.__vitroCardModStyle = style;
    vitroAfterUpdate();
  };
  if (el.shadowRoot) put();
  Promise.resolve(el.updateComplete).then(put, put);
}
// Set once the card had its first render (its updateComplete, or a second after it was made): a 0 px card from then
// on draws nothing, and its island collapses.
let cardSettled = false;
// Where the page is with its card, for whoever drives it from outside (the parity harness's island-shot.mjs, which
// can't see this module's variables): the card settled (its sizes sent), HA's error card stands in (no card to
// settle: its setConfig refused the config), the page shows its "Connection lost" note while no states arrive (no
// card yet), or the frontend watch reported. Read only.
const vitroIslandState = window.__vitroIsland = { settled: false, settledAt: 0, error: false, waiting: false, needsFrontend: false };
let resizeNow = null;
let resizeMeasure = null;
const CARD_SETTLE_MS = 1000;
function settleCard(el) {
  const first = el && el.updateComplete && typeof el.updateComplete.then === 'function' ? el.updateComplete : sleep(CARD_SETTLE_MS);
  Promise.race([Promise.resolve(first).catch(() => {}), sleep(CARD_SETTLE_MS)]).then(() => {
    cardSettled = true;
    vitroIslandState.settled = true;
    // The monotonic clock (Date stands still in the parity harness's shots); none in the contract test's sandbox.
    vitroIslandState.settledAt = typeof performance !== 'undefined' ? performance.now() : 0;
    vitroReportGrid(el);
    if (resizeNow) resizeNow();
    // How its card is drawn, now and as card-mod's late styles land (it applies them as its element connects).
    vitroReportCover();
    // Its size too: a card that draws late inside a fixed slot (a chart's legend once the chart has rendered) runs past
    // its bottom without resizing #mount. The resize observer watches the card's own boxes for that as well
    // (vitroCardBoxes); these rechecks catch what grows deeper inside. reportSize reads the cover as well.
    for (const ms of VITRO_COVER_RECHECK_MS) setTimeout(() => { if (cardEl === el) { if (resizeNow && !VITRO_FILL) resizeNow(); else vitroReportCover(); } }, ms);
    vitroCardSize(el).then((size) => {
      const n = Number(size);
      sendBridge({ type: 'cardSize', size: Number.isFinite(n) && n >= 0 ? n : 1 });
    });
  });
}
// hui-grid-section's `--row-size` and `--column-size` on the card's slot, set only when HA sets them (a number).
function vitroSlotVar(el, name, v) {
  const n = Number(v);
  if (v !== null && v !== undefined && Number.isFinite(n)) el.style.setProperty(name, String(n));
  else el.style.removeProperty(name);
}
// hui-card's getElementGridOptions, which HA's grid section sizes the card's slot by: the card's getGridOptions()
// (`|| {}`: some return undefined), else its old getLayoutOptions() migrated (columns and their bounds x 3), else
// none. Only in a sections grid, the one layout that asks; sent when it changes.
let vitroGridSent = null;
function vitroGridOptions(el) {
  try {
    if (typeof el.getGridOptions === 'function') return el.getGridOptions() || {};
    if (typeof el.getLayoutOptions === 'function') {
      const o = el.getLayoutOptions() || {};
      const x3 = (v) => (typeof v === 'number' ? v * 3 : v);
      const out = { columns: x3(o.grid_columns), max_columns: x3(o.grid_max_columns), min_columns: x3(o.grid_min_columns),
        rows: o.grid_rows, max_rows: o.grid_max_rows, min_rows: o.grid_min_rows };
      for (const k of Object.keys(out)) if (out[k] === undefined) delete out[k];
      return out;
    }
  } catch (e) {}
  return {};
}
function vitroReportGrid(el) {
  if (VITRO_LAYOUT !== 'grid' || !el || el !== cardEl) return;
  const options = vitroGridOptions(el);
  let text;
  try { text = JSON.stringify(options); } catch (e) { return; }
  if (text === vitroGridSent) return;
  vitroGridSent = text;
  sendBridge({ type: 'gridOptions', options });
}
// HA's computeCardSize, the weight its masonry view places a card by: the card's getCardSize(), 1 when it throws, has
// none, or takes more than 500 ms.
function vitroCardSize(el) {
  if (!el || typeof el.getCardSize !== 'function') return Promise.resolve(1);
  try {
    return Promise.race([Promise.resolve(el.getCardSize()), sleep(500).then(() => { throw new Error('timeout'); })]).catch(() => 1);
  } catch (e) {
    return Promise.resolve(1);
  }
}
boot();
</script>
</body>
</html>
""".trimIndent()
        }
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

/**
 * What an island's page paints under its card: one opaque [color] (the view's, or a card's fill round the island over
 * it), or, on a view that isn't one color (null), the view's own background with the translucent [fills] of the cards
 * round the island over it, nearest first.
 */
internal data class Backdrop(val color: Int?, val fills: List<Int>)
