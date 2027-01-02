/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.GlassworksApp
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.Engine
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.vitro.clarity.ClarityHttp
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.ClientRequests
import dev.glassworks.engine.vitro.data.EntityFollows
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.CardModPanel
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.HomeWelcomeRead
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.data.panelListed
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.RecorderStorage
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.camera.pageCameraPlayers
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.ui.shelf
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.theme.hostThemeMessage
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.HeaderActions
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.HaFieldFocus
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroPageCallbacks
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cardFailedInIsland
import dev.glassworks.engine.vitro.ui.leaveForFrontend
import dev.glassworks.engine.vitro.ui.IdleBlock
import dev.glassworks.engine.vitro.ui.islandPagesGone
import dev.glassworks.engine.vitro.ui.matchedNeedFrontend
import dev.glassworks.engine.vitro.ui.retryIslandGiveUps
import dev.glassworks.engine.vitro.ui.svgNeedsFrontend
import dev.glassworks.engine.vitro.ui.onSubview
import dev.glassworks.engine.vitro.ui.onceStill
import dev.glassworks.engine.vitro.ui.subviewBack
import dev.glassworks.engine.vitro.ui.touchScreen
import dev.glassworks.i18n.Catalog
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.WebContexts
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

private enum class PageVisit { LOAD, PUSH, REPLACE, WEB }

/**
 * Vitro: experimental native Android Lovelace rendering [Engine] for Glassworks.
 *
 * Wraps a [fallback] browser [Engine] (e.g., GeckoEngine). When [enabled] is false, every call
 * delegates transparently to [fallback] with zero overhead. When [enabled] is true, Vitro renders
 * Home Assistant Lovelace dashboards natively over HA's WebSocket API without booting [fallback]
 * at all—falling back lazily only for non-dashboard pages (such as `/auth/authorize` login or
 * Blueprint import dialogs).
 */
class VitroEngine(
    val fallback: Engine,
    private val settings: (Context) -> EngineSettings,
    private val enabled: (Context) -> Boolean = { true },
    private val tokenProvider: (force: Boolean, done: (HaToken) -> Unit) -> Unit = { _, done -> done(HaToken.SignedOut("no sign-in")) },
    private val socketFactory: (String) -> HaSocket = HaDashboardClient::connectLongLived,
    private val logTag: String = "Glassworks.Vitro",
    /**
     * The test hold's dashboard (ScreenPolicy.testDashboard: a loopback or local network page, only while a test holds the screen), or
     * null. Clarity's native harness runs only while it is Clarity's reference dashboard ([VitroClarity]).
     */
    private val testDashboard: (Context) -> String? = { c ->
        (c.applicationContext as? GlassworksApp)?.glassworks?.screen?.testDashboard
    },
    /** The Home Assistant the panel's sign-in is for ([HaAuth.signedInBase]): its token goes to that origin only. */
    private val signedInBase: () -> String? = { dev.glassworks.auth.HaAuth.signedInBase },
    /** Process-wide monotonic sign-in number (`HaAuth.signInGeneration`); null only for synthetic test providers. */
    private val signInNumber: (() -> Long)? = if (tokenProvider === HaToken.panel) ({ dev.glassworks.auth.HaAuth.signInGeneration }) else null,
) : Engine {

    @Volatile private var activeInProcess: Boolean? = null
    @Volatile private var activePage: VitroPage? = null

    /** How Clarity's harness reaches its fake Home Assistant ([VitroClarity]); tests give one that touches no network. */
    internal var clarityHttp: ClarityHttp = ClarityHttp.Loopback

    /** DeviceParityRun alone needs the batch number when a view goes to the frontend. */
    internal var logParityScreens = false

    /** How often a page's connection is checked and its token asked for again ([HaDashboardClient]); tests shorten it. */
    internal var keepAliveMs: Long = HaDashboardClient.KEEP_ALIVE_MS

    /** The waits between a page's retries of a dashboard config HA failed to give ([HaDashboardClient]); tests shorten them. */
    internal var configRetryMs: LongArray = HaDashboardClient.CONFIG_RETRY_MS

    /** Whether a page starts from what the last start kept on disk ([WarmStart]); tests and measurements turn it off. */
    internal var warmStart: Boolean = true

    /** The app, once Vitro has seen it: where the island server keeps its port ([IslandPort]). */
    @Volatile private var appContext: Context? = null

    /**
     * The island proxy's session again after Home Assistant refused its token (a 401 on a proxied `/api/` request): a
     * forced refresh, handed to every consumer. For the island server to retry once with; [done] runs on any thread.
     */
    fun renewIslandSession(done: (Pair<String?, String?>) -> Unit) {
        val page = activePage ?: return done(null to null)
        page.renewIslandSession { s -> done(s.first to s.second) }
    }

    val islandServer: VitroIslandServer = VitroIslandServer(
        session = { activePage?.islandSession() ?: (null to null) },
        log = { msg -> Log.d(logTag, "island: ${forLog(msg)}") },
        resources = { activePage?.resourceUrls().orEmpty() },
        portMemory = IslandPort { appContext },
        renewSession = { done -> renewIslandSession(done) },
        fonts = { name -> if (name == "inter.ttf") appContext?.let { dev.glassworks.ui.Inter.fileBytes(it) } else null },
        sessionId = { activePage?.islandAuthSession() ?: Triple(null, null, null) },
        renewSessionId = { done -> activePage?.renewIslandSession(done) ?: done(Triple(null, null, null)) },
    )

    /**
     * The island server's loopback origin, started now: the second origin a locked-down [fallback] lets pages load
     * (`EngineSettings.localOrigin`), for the islands alone. Home Assistant's own pages load from Home Assistant.
     * With [context], on the port it had last time.
     */
    fun islandOrigin(context: Context? = null): String {
        context?.let(::seeApp)
        return islandServer.ensureStarted()
    }

    private fun seeApp(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }
    @Volatile private var startedSettings: EngineSettings? = null
    @Volatile var lastMetrics: VitroMetrics = VitroMetrics()
        private set

    override val started: EngineSettings?
        get() = if (activeInProcess == true) startedSettings else fallback.started

    override val name: String
        get() = if (activeInProcess == true) VERSION_NAME else fallback.name

    override val lockedDown: Boolean
        get() = fallback.lockedDown

    /** The islands start from HA's `localStorage` (#881): only while Vitro draws in this process. */
    override val keepsPageStorage: Boolean
        get() = activeInProcess == true

    override fun isContentProcess(processName: String): Boolean = fallback.isContentProcess(processName)

    /** The fallback's: GeckoView may have opened (a dashboard Vitro hands to it), and Vitro saves nothing it would lose. */
    override fun beforeRestart(done: () -> Unit) = fallback.beforeRestart(done)

    /**
     * Vitro asks for the dashboard's address each time it needs it. The browser under it doesn't, which shows Home
     * Assistant's own pages and the web cards: it has to take on the new one.
     */
    override fun readdress(context: Context, done: (Boolean) -> Unit) {
        val was = startedSettings
        if (activeInProcess != true || was == null) return fallback.readdress(context, done)
        val now = settings(context.applicationContext)
        fallback.readdress(context) { taken ->
            if (taken) startedSettings = was.copy(secureHosts = now.secureHosts, dashboard = now.dashboard)
            done(taken)
        }
    }

    override val addressOpen: Boolean get() = fallback.addressOpen

    /** HA's profile language as Vitro's own connection hears it, live: one listener per engine ([VitroLanguageWatch]). */
    override fun watchLanguage(changed: (String) -> Unit): AutoCloseable = languageWatch.watch(changed)
    private val languageWatch = VitroLanguageWatch()

    /** While Vitro draws in this process, the page's ([PageDrawing.drawing]): nothing on screen yet before it opens. */
    override fun drawing(): Drawing? =
        if (activeInProcess == true) activePage?.labs?.drawing ?: Drawing(null) else fallback.drawing()

    override fun open(activity: Activity, host: PageHost, background: Int): Page {
        seeApp(activity)
        val useVitro = activeInProcess ?: enabled(activity.applicationContext).also { activeInProcess = it }
        if (!useVitro) return fallback.open(activity, host, background)

        val cfg = settings(activity.applicationContext)
        // The address is still the one the browser under it has, which takes a new one only by [readdress].
        startedSettings = (startedSettings?.let { cfg.copy(secureHosts = it.secureHosts, dashboard = it.dashboard) } ?: cfg).also(dev.glassworks.engine.vitro.scripts.ScriptCards::start)
        MdiIcons.init(activity.applicationContext)
        // HA's frontend strings, kept per frontend version and language for a start without HA (HaFrontend).
        HaFrontend.cacheDir = java.io.File(activity.applicationContext.cacheDir, HaPageData.FRONTEND_CACHE)
        Log.i(logTag, "Starting $VERSION_NAME (native Lovelace renderer; fallback=${fallback.name.ifEmpty { "lazy" }})")
        // A recreated activity opens a new page: the old one's socket and reader thread go with it.
        activePage?.close()
        return VitroPage(activity, host, background).also { activePage = it }
    }

    private inner class VitroPage(
        private val activity: Activity,
        private val host: PageHost,
        private val backgroundColor: Int,
    ) : Page {
        private val main = Handler(Looper.getMainLooper())
        private val recorder = RecorderStorage(main, host::trusts, { fallback.started != null }) {
            fallback.open(activity, it, android.graphics.Color.TRANSPARENT)
        }
        private val container = TouchedFrame(activity).apply { setBackgroundColor(backgroundColor) }
        private val assist = AssistDialog(activity, host, fallback, container, backgroundColor, { HandoffLook.of(vitroView.headerTheme()) }) { vitroView.cover.assistCovering = it }
        /** Which Home Assistant is the panel's own. */
        private val panelHome = PanelHome({ settings(activity.applicationContext).dashboard }, { testDashboard(activity.applicationContext) }, signedInBase)
        private val touchScreen = activity.touchScreen()
        private val store = EntityStore()
        private val vitroView = VitroView(dev.glassworks.engine.vitro.ui.dashboardContext(activity, startedSettings), store, backgroundColor).also(dev.glassworks.engine.vitro.ui.OpenWindows::page)
        private val cameraTalk = CameraTalkPage(host, vitroView.cover) { main.post(it) }
        private var fallbackPage: Page? = null
        private val frontPage get() = fallbackPage?.takeIf { fallbackInFront() }
        @Volatile private var client: HaDashboardClient? = null
        private fun clientFor(signIn: Long?): HaDashboardClient? =
            client?.takeIf { signIn == null || (it.signIn == signIn && (signInNumber == null || signInNumber.invoke() == signIn)) }
        private fun sameSignIn(signIn: Long?): Boolean =
            signIn == null || (pageSignIn == signIn && (signInNumber == null || signInNumber.invoke() == signIn))
        private val signIn = VitroSignIn(main)

        /** Tokens HA refused, kept across the page's sign-in retries ([signInRetry]): any other load forgets them. */
        private val refused = VitroSignIn.Refused()
        private var signInRetry = false

        /** A network that comes up wakes the connection's reconnect at once, rather than after its backoff, until [close]. */
        private val networkWake = dev.glassworks.engine.vitro.data.NetworkWake(activity) {
            main.post { if (!disposed) client?.networkAvailable() }
        }
        private var stopPageCallbacks: (() -> Unit)? = null
        private val islandPages = IslandPages(host, islandServer, main, logTag, { currentOrigin }, { disposed }, { navigateInPlace(it) }) { vitroView.islandPagesGone(it) }

        /** The islands to tell when a new token or the signed-in user arrives ([VitroCardContext.watchToken]). Any thread. */
        private val tokenWatchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        /**
         * Whether the connection to Home Assistant is up, and the islands to tell when it goes down or comes back
         * ([VitroCardContext.watchConnection]). Any thread.
         */
        private val haConnected: Boolean get() = connectedGeneration == clientGeneration
        private val connectionWatchers = java.util.concurrent.CopyOnWriteArraySet<(Boolean) -> Unit>()

        /** The islands to tell when Home Assistant's config arrives ([VitroCardContext.watchConfig]). Any thread. */
        private val configWatchers = java.util.concurrent.CopyOnWriteArraySet<(JSONObject) -> Unit>()

        /** Counts the connections that came up ([VitroCardContext.haConnectionEpoch]). */
        @Volatile private var connectionEpoch = 0L

        /** The client ([clientGeneration]) whose connection is up, -1 when none is: a new client starts down. */
        @Volatile private var connectedGeneration = -1

        /**
         * Tells the islands the connection of the client of [generation] is [up] (or down), once per change. A new
         * client's first connection is a change too, so the islands' subscriptions start on it. One at a time: a client
         * being replaced can't write its state after the new one's, and watchers hear each change once, in order.
         */
        @Synchronized
        private fun connectionIs(up: Boolean, generation: Int) {
            if (generation != clientGeneration) return
            val now = if (up) generation else -1
            if (connectedGeneration == now) return
            connectedGeneration = now
            if (up) connectionEpoch++
            connectionWatchers.forEach { runCatching { it(up) } }
        }

        /** What [host] last heard of the shown dashboard's connection, or null when it has to hear it anew. */
        private var reportedConnection: Boolean? = null

        /** Tells [host] of a loss or a recovery, once: the client says "disconnected" for every try that fails. Main thread. */
        private fun reportConnection(connected: Boolean) {
            if (reportedConnection == connected) return
            reportedConnection = connected
            host.onDashboardConnection(connected)
        }

        /**
         * Moves to a new client generation (the client is replaced, closed or signs in again) and gives it. Islands whose
         * connection was up hear it go down now: the old client's own `onDisconnected` no longer reaches them, and the
         * new client's first connection is then a change they start their subscriptions on.
         */
        @Synchronized
        private fun retireClient(): Int {
            val next = ++clientGeneration
            shelf.reset() // what it follows was this client's
            if (connectedGeneration != -1) {
                connectedGeneration = -1
                connectionWatchers.forEach { runCatching { it(false) } }
            }
            return next
        }

        /**
         * What the fallback page reports, on its way to [host]. Only while it is in front: a page behind the native
         * dashboard shows no loading or offline screen and says nothing of where it is. A move of Home Assistant's own
         * frontend to a dashboard Vitro draws (a sidebar tap, a link) hands the page back to the native view. Loads,
         * permissions and ports always go through; a crashed content process only while the page is in front.
         */
        private val fallbackHost = object : FallbackHost(host, ::fallbackInFront, { if (!trip.painted) main.post { if (!disposed && fallbackInFront()) goBack() } }) {
            override fun onPageStart(url: String) {
                if (fallbackInFront()) {
                    handBack.loading = true
                    recorder.frontend(url, newDocument = true); shelf.onFallbackUrl(url)
                    trip.started(url); vitroView.cover.webDialog = false
                    host.onPageStart(url)
                }
            }
            // A load that stopped isn't a page to use yet: only a failed one uncovers HA's page (its error).
            override fun onPageStop(success: Boolean) {
                handBack.loading = false
                if (!success) trip.failed()
                if (fallbackInFront()) host.onPageStop(success)
            }
            override fun onFirstPaint() { trip.firstPaint(); client?.onFirstPaint(); if (fallbackInFront()) host.onFirstPaint() }
            override fun onLocationChange(url: String?) {
                if (!fallbackInFront() || handBack.turnsBack(url)) return
                if (handBack.location(url)) currentUrl = url?.takeIf { OAuth.origin(it) == currentOrigin && !FallbackReturn.inFrontendWorkflow(it) }
                val from = fallbackLocation
                if (url != null) {
                    fallbackLocation = url; trip.moved(url); recorder.frontend(url)
                    // HA's dialog opens over the same dashboard. Its initial load isn't a return, nor is the empty page a new
                    // browser view starts with, which it can report after the tap it opens for.
                    if (toolbarVisit?.let { samePage(it.url, url) || url == "about:blank" && !trip.began } == true) return
                    finishToolbarVisit()
                    if (linkState.holdsEdit(url, proxyOrigin, ::isWholeWebDashboard, trip)) {
                        if (FrontendLinks.hasEditParam(url)) host.onLocationChange(url)
                        return
                    }
                }
                // HA's router finishing the arrow's move (`/`, then the default panel) keeps it; any other location drops it.
                if (pendingBack && url != null && FallbackReturn.isRoot(url, proxyOrigin)) return
                pendingBack = false
                if (url != null && FallbackReturn.haBackArrow(currentUrl, from, url, proxyOrigin, history, ::drawsNatively)) {
                    Log.i(logTag, "Home Assistant's back arrow left the page Vitro opened: back to the view it came from")
                    pendingBack = true
                    main.post { if (pendingBack && !disposed && fallbackInFront()) { pendingBack = false; backToNative() } }
                    return
                }
                // A location change alone cannot release an editor or a page waiting for a retry.
                if (root.routed(url)) return
                if (url != null && !edited.waitsForIdle(url) && FallbackReturn.handsBack(url, proxyOrigin, ::isWebDashboard)) {
                    handBack.schedule(url)
                    return
                }
                if (linkState.consumeClosedEdit()) currentUrl = null
                edited.look()
                url?.let { labs.followFrontend(it) }
                host.onLocationChange(url)
            }
            override fun onBlocked(reason: String) { if (fallbackInFront()) { trip.blocked(); host.onBlocked(reason) } }
            override fun onContentGone(killed: Boolean) {
                recorder.disconnect()
                // In front, it's the page the user sees: the activity starts it over, as for any engine's page.
                if (fallbackInFront()) {
                    curtain.finish(); vitroView.cover.webDialog = false
                    host.onContentGone(killed)
                    return
                }
                // Behind the native dashboard (which doesn't run in Gecko), only the hidden page went with the content
                // process (islands, in the same runtime, are reopened by their own hosts). It starts over in place,
                // empty, as showVitroLayer leaves it. The activity isn't told: its answer, restart(), would close
                // the native WebSocket and draw the whole dashboard again for a page the user wasn't looking at.
                // Marked now: a page sent to the fallback before the restart below runs restarts it first (openInFallback),
                // instead of loading into the session that went.
                fallbackFresh = false
                main.post {
                    // Disconnecting during the final recorder read can already have queued a restart.
                    if (disposed || fallbackInFront() || fallbackFresh) return@post
                    Log.w(logTag, "The hidden fallback page lost its content process (${if (killed) "killed" else "crashed"}); it starts over, the native dashboard stays")
                    fallbackPage?.restart()
                    fallbackFresh = true
                }
            }
            override fun onConnect(port: PagePort) {
                val origin = currentOrigin
                if (fallbackInFront()) {
                    handBack.connect(port, currentUserId()?.takeIf { sameSignIn(pageSignIn) && PanelOrigin.same(signedInBase(), port.url) })
                    trip.connected(port); linkState.onEditConnected(trip)
                }
                if (fallbackInFront() && origin != null && fallbackLocation?.let { OAuth.origin(it) } == origin) {
                    recorder.connect(origin, port)
                    toolbarVisit?.connect(port)
                    vitroView.sidebar.connect(port)
                }
                host.onConnect(port)
            }
            override fun onPortMessage(port: PagePort, message: JSONObject) {
                if (message.optString("type") == "moreInfoClosed") {
                    if (fallbackInFront()) handBack.closed(port, message)
                    return
                }
                // The final reply can arrive after the native view has covered HA.
                if (message.optString("type") == "recorder") return recorder.message(port, message)
                if (!disposed && message.optString("type") == "pageStorage") {
                    if (fallbackInFront()) recorder.changed(port)
                    // pagehide can arrive after Back. The sidebar verifies the top document and its origin.
                    if (vitroView.sidebar.reported(port, message) || fallbackInFront()) host.onPortMessage(port, message)
                    return
                }
                if (fallbackInFront()) {
                    trip.says(port, message.optString("type"), message.optLong("settleMs"))
                    toolbarVisit?.let { visit ->
                        visit.message(port, message.optString("type")) {
                            main.post { if (!disposed && toolbarVisit === visit && fallbackInFront()) { loadPage(visit.returnUrl, PageVisit.REPLACE); vitroView.sayUnsaved(message) } }
                        }
                    }
                    if (message.optString("type") == "headerClosed") return
                    if (message.optString("type") == "dialog") { if (port.topLevel && PanelOrigin.same(currentOrigin, port.url)) vitroView.cover.webDialog = message.optBoolean("open"); return }
                    host.onPortMessage(port, message)
                }
            }
        }

        /**
         * The last native dashboard view the page showed, set once its config is on screen (a dashboard HA has no
         * config for never is): where Back and Reload dashboard return from the fallback.
         */
        private var lastNativeUrl: String? = null
            set(value) {
                if (field == value) return
                field = value
                pageWatchers.forEach { it() }
            }

        /** Styles whose template reads the address ([VitroSession.watchPage]). */
        private val pageWatchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        /** card-mod's `panel` for the view [viewIndex] of the dashboard on screen. */
        private fun cardModPanel(viewIndex: Int): JSONObject {
            val path = LovelaceParser.parseRoute(lastNativeUrl ?: currentUrl.orEmpty()).first ?: HaDashboardClient.DEFAULT_DASHBOARD_PANEL
            val index = viewIndex.takeIf { it >= 0 } ?: vitroView.currentViewIndex
            return CardModPanel.of(path, client?.panels()?.panel(path), vitroView.dashboard?.views?.getOrNull(index), index, vitroView.viewport.widthDp <= 870)
        }

        private val handBack = DashboardHandBack(main, { vitroView.header.sidebarInView() }, { frontendPanel("$currentOrigin$it") }, { url, view -> if (!disposed && fallbackInFront()) handBackNow(url, view) }) { fallbackPage?.canGoBack == true }

        /** HA's back arrow ([FallbackReturn.haBackArrow]), queued as Back; false once a location other than a root supersedes it. */
        private var pendingBack = false

        private var toolbarVisit: HeaderHandoff? = null
        private val linkState = FrontendLinkState()

        private fun sameDisplayedView(a: String, b: String) = landsOn(a, b, displayedDashboard, vitroView.dashboard, currentUserId())

        private fun handBackNow(url: String, closedView: String?, forgetDash: Boolean = false) {
            Log.i(logTag, "Home Assistant's frontend went to a dashboard Vitro draws: ${logDestination(url, logParityScreens)}")
            if (linkState.clearsHistoryOnHandBack(url, closedView, currentUrl, ::sameDisplayedView)) {
                currentUrl = null; if (history.lastOrNull()?.let { sameDisplayedView(url, it) } == true) history.removeLast()
            }
            if (forgetDash) readAgain(LovelaceParser.parseRoute(url).first)
            load(url)
        }
        private fun finishEdit(url: String): Unit = if (FallbackReturn.handsBack(url, proxyOrigin, ::isWebDashboard)) handBackNow(url, null, forgetDash = true)
            else { linkState.consumeClosedEdit(); currentUrl = url; edited.look(); labs.followFrontend(url); host.onLocationChange(url) }

        private fun finishToolbarVisit() {
            // HA calls reload_resources before offering Refresh. Either choice (or Back)
            // needs the fresh list, including the normal island and warm-cache updates.
            if (toolbarVisit?.reloadResources == true) {
                vitroView.awaitFreshResources()
                client?.fetchResources()
            }
            toolbarVisit = null
        }

        private val frontendDashboards = FrontendDashboards()
        /** What Settings → Labs shows ([Engine.drawing]). */
        val labs = PageDrawing(vitroView, frontendDashboards, ::currentUserId, panelHome::onPanelsHa) { displayedDashboard }
        /** Where Home Assistant's `/` leads: the panel's page, set to Default. */
        private val root: RootPanel = RootPanel(main, { if (warmStart) WarmDashboardCache.of(activity) else null }, panelHome::onPanelsHa, container, object : RootPanel.Page {
            override val start get() = settings(activity.applicationContext).dashboard
            override val drawn get() = displayedDashboard != null || fallbackInFront() || NativePanels.isOpen(vitroView)
            private val location get() = if (fallbackInFront()) fallbackLocation else currentUrl
            private fun known(address: String) = vitroView.dashboard?.takeIf { displayedDashboard == (OAuth.origin(address) to LovelaceParser.parseRoute(address).first) }
            override fun shows(address: String) = if (known(address) != null) sameDisplayedView(address, location.orEmpty()) else startsAt(address, location)
            override fun startView(address: String) = known(address)?.startUrl(address, currentUserId())
            override fun whenUnused(go: () -> Unit) = if (fallbackInFront()) trip.askWhenIdle() else if (!assist.showing && vitroView.unused()) go() else Unit
            override fun open(address: String) = loadPage(address, PageVisit.REPLACE)
        }).also { vitroView.sidebar.rootLeadsTo = it::at }
        private val start: StartPage = StartPage({ settings(activity.applicationContext).dashboard }, root, { lastNativeUrl }, ::isWebDashboard) {
            landsOn(it, currentUrl, displayedDashboard, vitroView.dashboard, currentUserId())
        }

        /** The fallback page's latest location: where it was opened, then where Home Assistant's frontend went. */
        private var fallbackLocation: String? = null

        /** False until the fallback page shows a page: then the next one starts it over, without that page's history. */
        private var fallbackFresh = true

        /** HA's frontend has the page ([openInFallback]) until the native view takes it back ([showVitroLayer]), whatever the [curtain] shows. */
        private var fallbackFront = false
        private fun fallbackInFront(): Boolean = fallbackFront && fallbackPage != null

        /** The hand-off between the native view and HA's frontend, so it never looks like the app starting over (#1892). */
        private val trip: HandoffTrip = HandoffTrip(HandoffCurtain(container, vitroView, main, { HandoffLook.of(vitroView.headerTheme()) }), { Log.i(logTag, it) },
            onReady = { main.post { if (!linkState.onEditReady(trip)) edited.look() } }, onIdle = { main.post { if (!disposed && fallbackInFront() && linkState.finishEditIfIdle(fallbackLocation)?.also(::finishEdit) != null) return@post; edited.idle(); root.idle() } })
        private val curtain get() = trip.curtain

        /** What HA's frontend draws for a dashboard Vitro couldn't, taken back once an edit makes it one Vitro can. */
        private val edited: EditedDashboards = EditedDashboards(at = { fallbackLocation.takeIf { fallbackInFront() && !disposed } },
            mine = { toolbarVisit == null && linkState.editView == null && LovelaceParser.isDashboardUrl(it) && panelHome.onPanelsHa(it) && !frontendPanel(it) && !webStrategy(it) },
            listed = ::panelListed,
            fetch = { path, done -> client?.readConfig(path) { config, none -> main.post { if (!disposed) done(config, none) } } },
            load = { client?.fetchDashboard(it) }, release = { client?.releaseDashboard() },
            draws = ::drawsEdited,
            later = { ms, run -> main.postDelayed({ if (!disposed) run() }, ms) },
            whenIdle = trip::askWhenIdle,
            again = { frontendDashboards.edited(currentOrigin to it) },
        ) { url ->
            Log.i(logTag, "Vitro can draw this dashboard now: it takes the page back")
            val key = OAuth.origin(url) to LovelaceParser.parseRoute(url).first
            frontendDashboards.edited(key)
            readAgain(key.second) // its views are from before the edit
            load(url)
        }

        /** The native dashboard's picture, [capture]'s answer while it covers HA's loading page (#1905, #1892). */
        private val handoff = HandoffPicture(container, vitroView) { Log.i(logTag, it) }

        private fun frontendPanel(url: String) = OAuth.origin(url) == currentOrigin && client?.panels()?.frontendPanel(url) == true

        private fun panelListed(path: String) = client.panelListed(path)

        private fun webStrategy(url: String) =
            StrategyPanels.webOnly(url, client?.haConfig?.takeIf { OAuth.origin(url) == currentOrigin })

        private fun isWholeWebDashboard(url: String): Boolean =
            (OAuth.origin(url) to LovelaceParser.parseRoute(url).first) in frontendDashboards ||
                frontendPanel(url) || HomeDashboardStrategy.webOnly(url, client?.haConfig) || webStrategy(url)

        /** A panel or dashboard that stays in HA's frontend even after a location change. */
        private fun isWebDashboard(url: String): Boolean {
            val key = OAuth.origin(url) to LovelaceParser.parseRoute(url).first
            val newer = edited.newer(url).takeIf { key.first == currentOrigin }
            return (if (newer != null) !drawsEdited(url, newer) else key in frontendDashboards || isWebView(url)) ||
                frontendPanel(url) || HomeDashboardStrategy.webOnly(url, client?.haConfig) || webStrategy(url)
        }

        private fun isWebView(url: String): Boolean = FrontendLinks.isWebView(url, vitroView, displayedDashboard, currentUserId())

        /** The signed-in Home Assistant user's id, or null while it isn't known. */
        private fun currentUserId(): String? = client?.currentUser?.optString("id", "")?.ifEmpty { null }

        private var currentUrl: String? = null
        @Volatile var currentOrigin: String? = null
        @Volatile private var currentDashboardPath: String? = null
            set(value) { if (field != value) vitroView.scheduler.routeLog.invalidate(replan = false); field = value }

        /** The origin and dashboard path of the config [vitroView] shows, set when it arrives. */
        private var displayedDashboard: Pair<String?, String?>? = null
            set(value) { field = value; rereading = null }
        /** The dashboard on screen as it was before an edit, until HA answers with it as it is now ([readAgain], #4117). */
        private var rereading: Pair<String?, String?>? = null
        /** The header works meanwhile: on [currentUrl], where the edit ended, for the view on screen may be another. */
        private fun rereads() = rereading != null && rereading == (currentOrigin to currentDashboardPath)
        private var configured: (String?, DashboardConfig) -> Unit = { _, _ -> } // a dashboard's config, as HA's answer to the client

        /** Bumped for every new client: callbacks of a client that was replaced or closed are dropped. */
        @Volatile private var clientGeneration = 0
        @Volatile private var disposed = false

        /** True while a native dashboard owns the page; false once the fallback took it over. */
        private var nativeActive = false

        private val clarity = PageClarity(
            vitroView, store, logTag, { testDashboard(activity.applicationContext) }, { clarityHttp }, ::watchRuntimeEntity,
        )

        private val entities = DashboardEntities(
            main = main, client = { client }, disposed = { disposed },
            sidebarEntities = { vitroView.sidebar.entityIds }, connectionBanner = vitroView::setConnectionBanner,
            isAttached = { vitroView.isAttachedToWindow }, postOnAnimation = { vitroView.postOnAnimation(it) },
            setAwaitingOtherViews = { awaiting, notify -> vitroView.scheduler.setAwaitingOtherViewsStates(awaiting, notify) },
            shelvedEntities = { vitroView.shelf.shelvedEntities() },
            shelvedFollowsAll = { vitroView.shelf.shelvedFollowsAll() },
        )

        /** Bumped with every dashboard config: a walk an island of the previous one reported late is dropped. */
        private var walkGeneration = 0
        /** What the page's dialogs follow while they're open, on the current client. */
        private val follows = EntityFollows(main)
        /** The islands' registry feed, on the current client ([IslandRegistryFeed]). */
        private val registryFeed = IslandRegistryFeed(main, { disposed }, { client })
        private val shelf = VitroShelfHost(
            vitroView, entities, { client }, { disposed },
            { displayedDashboard }, { displayedDashboard = it }, { lastNativeUrl = it }, ::currentUserId,
            { walkGeneration }, { walkGeneration = it }, labs::publish, { if (nativeActive) readyWhenBuilt("vitro") },
        )
        private fun followAllForIsland(viewIndex: Int, generation: Int = walkGeneration) = shelf.followAllForIsland(viewIndex, generation)

        private fun watchRuntimeEntity(id: String) = entities.watchRuntime(id)

        /** Where the island server proxies to: the loaded origin, or before any load the configured one (sign-in first). */
        val proxyOrigin: String? get() = currentOrigin ?: settings(activity.applicationContext).dashboard?.let(OAuth::origin)

        /** The page ends, or its activity is gone: close the Home Assistant connection, so its reader thread no longer holds this page. */
        override fun close() {
            cameraTalk.setActive(false)
            if (disposed) return
            disposed = true
            islandServer.closeStreams()
            handBack.clear(); linkState.clear(); root.forget()
            recorder.close()
            assist.close()
            firstReady.clear()
            clarity.stop()
            // The islands' pages and the fallback's go with the activity: nothing of this page keeps running.
            // closeIslands() cancels the pending builds too; closeMoreInfo() dismisses the sheet and makes a script-fields
            // lookup still out answer into nothing, so a disposed page opens no sheet.
            vitroView.closeMoreInfo()
            follows.settle()
            vitroView.closeIslands()
            curtain.finish(runSettle = false)
            fallbackPage?.close()
            fallbackPage = null
            stopPageCallbacks?.invoke()
            stopPageCallbacks = null
            networkWake.stop()
            // Dialogs and pop-up windows belong to this page/sign-in and go with it.
            closeDialogs()
            islandSurfaces.forget(clearFallback = true)
            fallbackSurfaces.forget()
            signIn.cancel()
            entities.cancel()
            retireClient()
            cachedToken = null; cachedSession = null // a picture still in a queue asks for it as it goes out
            registryFeed.clear()
            client?.close()
            client = null
            // Nothing builds on the page's session from now on.
            changeSession(null)
            if (activePage === this) activePage = null
        }
        @Volatile private var pendingViewPath: String? = null
        @Volatile var cachedToken: String? = null

        /** Origin, token, and process-wide sign-in number published as one value so 401 retries never cross sign-ins. */
        @Volatile private var pageSignIn: Long? = null
        @Volatile private var cachedSession: Triple<String, String, Long>? = null

        fun resourceUrls(): List<String> = vitroView.resourcesList.map { it.url }

        fun islandSession(): Pair<String?, String?> = islandAuthSession().let { it.first to it.second }

        fun islandAuthSession(): Triple<String?, String?, Long?> {
            val origin = proxyOrigin
            val s = cachedSession?.takeIf { VitroCardContext.sameOrigin(it.first, origin) && isCurrent(it.third) }
            return Triple(origin, s?.second, s?.third ?: signInNumber?.invoke())
        }

        fun renewIslandSession(done: (Triple<String?, String?, Long?>) -> Unit) {
            val c = client ?: return done(islandAuthSession())
            c.refreshToken(force = true) { done(islandAuthSession()) }
        }

        @JvmOverloads
        fun tokenFor(origin: String?, signIn: Long? = null): String? =
            cachedSession?.takeIf { VitroCardContext.sameOrigin(it.first, origin) && (signIn == null || it.third == signIn) && isCurrent(it.third) }?.second

        /** A token counts while its sign-in is the panel's. */
        private fun isCurrent(signIn: Long) = signInNumber == null || signInNumber.invoke() == signIn

        /**
         * The page's [VitroSession] for the Home Assistant at [haBase] and [sessionSignIn]: every call resolves its
         * client and sign-in number together once, at the point it is sent, so a stale bridge or delayed error toast
         * can never act on or show over a replacement sign-in (#4789).
         */
        private fun sessionFor(haBase: String, sessionSignIn: Long? = signInNumber?.invoke()): VitroSession {
            val reqs = ClientRequests(
                displayedPanel = { (displayedDashboard ?: rereading)?.second },
                client = { clientFor(sessionSignIn) },
                onServiceCall = { vitroView.session?.stateDraws?.acted() },
                onServiceUnavailable = { domain, service ->
                    if (!disposed && sameSignIn(sessionSignIn)) vitroView.showToast(HaToast.serviceUnavailable(domain, service))
                },
            )
            return VitroSession(
                haBase = haBase,
                store = store,
                accessToken = { tokenFor(haBase, sessionSignIn) },
                haConfig = { clientFor(sessionSignIn)?.haConfig ?: JSONObject() },
                pageUrl = { lastNativeUrl ?: currentUrl },
                watchPage = { onChange -> pageWatchers += onChange; ({ pageWatchers -= onChange }) },
                cardModPanel = { view -> cardModPanel(view.viewIndex) },
                haUser = { clientFor(sessionSignIn)?.currentUser ?: JSONObject() }, knownUserId = { clientFor(sessionSignIn)?.knownUserId },
                callService = { d, s, data, target -> reqs.callService(d, s, data, target) { _, _ -> } },
                watchEntity = { id -> main.post { if (sameSignIn(sessionSignIn)) watchRuntimeEntity(id) } },
                watchViewEntities = { view, ids -> main.post { if (sameSignIn(sessionSignIn)) ids.forEach { shelf.watchEntity(view, it) } } },
                loadDisplay = { ids -> clientFor(sessionSignIn)?.loadDisplayFor(ids) ?: false },
                watchAllEntities = { view -> main.post { if (sameSignIn(sessionSignIn)) followAllForIsland(view.viewIndex, view.walkGen) } },
                watchRegistries = { onChange -> registryFeed.watch(onChange) },
                watchToken = { onChange -> tokenWatchers += onChange; ({ tokenWatchers -= onChange }) },
                callServiceThen = { d, s, data, target, done -> reqs.callService(d, s, data, target) { o, _ -> done(o == ServiceCallOutcome.ACCEPTED) } },
                callServiceWithOutcome = { d, s, data, target, connection, done ->
                    reqs.callService(d, s, data, target, connection) { o, _ -> done(o) }
                },
                callServiceWithError = { d, s, data, target, done -> reqs.callService(d, s, data, target, done = done) },
                followWhile = follows::follow,
                openCalendarPage = { if (sameSignIn(sessionSignIn)) loadPage("$haBase/calendar", PageVisit.WEB) },
                callWs = reqs::call, connection = reqs::connection,
                navigate = { path -> if (sameSignIn(sessionSignIn)) navigateInPlace(path) },
                navigateReplace = { path -> if (sameSignIn(sessionSignIn)) navigateInPlace(path, replace = true) },
                openMoreInfo = { entityId -> if (sameSignIn(sessionSignIn)) frontPage.openMoreInfoInFront(moreInfoMessage(haBase, entityId), vitroView::openMoreInfo) },
                replaceMoreInfo = { entityId -> if (sameSignIn(sessionSignIn)) frontPage.openMoreInfoInFront(moreInfoMessage(haBase, entityId), vitroView::replaceMoreInfo) },
                fetchHistory = { ids, hours, done -> clientFor(sessionSignIn)?.fetchHistory(ids, hours, done) },
                fetchHistoryUntil = { ids, hours, endMs, done -> clientFor(sessionSignIn)?.fetchHistoryUntil(ids, hours, endMs, done) },
                fetchStateHistory = { id, hours, endMs, value, done -> clientFor(sessionSignIn)?.fetchStateHistory(id, hours, endMs, value, done) },
                subscribeForecast = { id, kind, onForecast -> clientFor(sessionSignIn)?.subscribeForecast(id, kind, onForecast) ?: {} },
                subscribeWs = reqs::subscribe, subscribeWsFresh = reqs::subscribeFresh,
                subscribeTemplate = { tpl, onRendered -> clientFor(sessionSignIn)?.subscribeTemplate(tpl, onRendered) ?: {} },
                subscribeTemplateWithError = { tpl, onRendered, onError ->
                    clientFor(sessionSignIn)?.subscribeTemplate(tpl, onRendered, onError) ?: run { onError(null); {} }
                },
                subscribeWsStarted = reqs::subscribeStarted,
                cameraPlayers = pageCameraPlayers(activity, main, haBase, { tokenFor(haBase, sessionSignIn) }, { clientFor(sessionSignIn) }, store),
                islandServer = islandServer,
                openIslandPage = { _ ->
                    val islandHost = islandPages.Host()
                    runCatching { cameraTalk.watch(fallback.open(activity, islandHost, android.graphics.Color.TRANSPARENT)) }.getOrNull()
                        ?.also { islandHost.page = it }
                        ?.also { islandSurfaces.prepare(it.view, hide = fallbackInFront() || curtain.returning) }
                },
                touch = touchScreen,
                needsFrontend = { view, card, tags, owners -> vitroView.cardNeedsFrontend(card, tags, owners, view.resources) },
                islandCardSize = { view, card, size -> vitroView.islandCardSize(card, size, view.serverGen) },
                islandFailed = { view, card, reason -> vitroView.cardFailedInIsland(card, reason, view.resources) },
                matchedNeedFrontend = { card, reason -> vitroView.matchedNeedFrontend(card, reason) },
                svgNeedsFrontend = { url, reason -> vitroView.svgNeedsFrontend(url, reason) },
                haConnected = { haConnected }, haConnectionEpoch = { connectionEpoch },
                watchConnection = { onChange -> connectionWatchers += onChange; ({ connectionWatchers -= onChange }) },
                watchConfig = { onChange -> configWatchers += onChange; ({ configWatchers -= onChange }) },
                pageStorage = { HaPageStorage.of(activity).items(haBase.ifEmpty { null }) },
                pageContext = WebContexts.current(activity, HaPageData.space),
                showToast = { toast -> if (!disposed && sameSignIn(sessionSignIn)) vitroView.showToast(toast) },
                openAssist = { listen, pipe -> if (sameSignIn(sessionSignIn)) vitroView.openAssist(listen, pipe) },
                signIn = sessionSignIn,
            ).also { it.cameraTalk = cameraTalk; it.page = vitroView.pageControls(host); it.onEnergyPrefsChanged = shelf::onEnergyPrefs; it.bindScriptForms(vitroView, { sameSignIn(sessionSignIn) }, ::fallbackInFront) }
        }

        private val history = ArrayDeque<String>()
        private var firstPaintReported = false

        private val port = object : PagePort {
            override val url: String? get() = currentUrl
            override val topLevel: Boolean = true
            override fun post(message: JSONObject) = handleFromHost(message)
        }

        override val view: View get() = container
        override fun setActive(active: Boolean) {
            cameraTalk.setActive(active)
            assist.setActive(active)
        }
        override fun setCovered(covered: Boolean) {
            vitroView.cover.set(covered)
            if (!covered) firstReady.onUncovered()
        }
        override fun setDark(dark: Boolean) = vitroView.cover.setDark(dark)
        override fun setBottomCover(area: android.graphics.Rect?) = vitroView.bottomCover.set(area)
        override fun openBlock(block: ViewBlock, done: (View?, ViewProblem?) -> Unit) =
            IdleBlock(vitroView, block, mayOpen = { path -> client?.takeIf { it.accessKnown() }?.mayOpen(path) },
                inFrontend = { if (it == CardScope.Opens.ASSIST) assist.showing else fallbackInFront() }, done).also { it.open() }

        init {
            // HA's own theme variables, read off the main thread before the first view resolves its theme.
            CompatWarmup.warmTheme()
            stopPageCallbacks = VitroPageCallbacks.register(
                activity, { vitroView.activityShown = it; if (!it) cameraTalk.hide() },
                { cameraTalk.setResumed(it); assist.setResumed(it) }, ::close, vitroView.keptViews,
                onLocaleChanged = { main.post { vitroView.onceStill { if (!disposed) vitroView.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording) } } },
            )
            vitroView.keptViews.home = { viewOf(start.native(), displayedDashboard, vitroView.dashboard, currentUserId()) }
            networkWake.start()
            // The device's zone is read once and kept (HaLocale.deviceTimeZone): this hears it change.
            HaLocale.watchDeviceZone(activity)
            vitroView.cover.onDialog = host::onDialog
            container.addView(vitroView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            vitroView.onMetrics = { m ->
                lastMetrics = m
                labs.built(m)
                entities.onViewBuilt(m.viewIndex)
                firstReady.onViewBuilt(m.viewIndex)
            }
            // A long view's first screen is drawn well before its last cards are added: that's the page's first paint, which
            // the app's start-up work waits for (AfterFirstFrame), and its limit on the loading cover counts from. Only for the
            // build the page's readiness waits on.
            vitroView.onFirstScreenDrawn = { index ->
                if (firstReady.pending && nativeActive && !disposed && !firstPaintReported && index == vitroView.currentViewIndex) {
                    firstPaintReported = true
                    host.onFirstPaint()
                }
                firstReady.onFirstScreenDrawn(index)
            }
            // A view's first build waits (up to a second) for its states, as HA's frontend does: no wrong layout first,
            // and no second build once they land.
            vitroView.holdFirstBuildForStatesMs = FIRST_STATES_WAIT_MS
            // And for the dashboard's Lovelace resources, which decide its islands and whether it goes to HA's frontend:
            // one answer per server, so only a cold start (or another HA) waits, and only when they land after the config.
            vitroView.holdFirstBuildForResourcesMs = FIRST_RESOURCES_WAIT_MS
            vitroView.onViewSelected = selected@{ v ->
                if (!shelf.restoring) entities.onViewSelected(v, vitroView.dashboard, shelf.walkedViews)
                if (!ownsRoute()) return@selected
                // A reload comes back to this view, even when it was selected after the initial load.
                val selectedPath = v.path ?: v.index.toString()
                pendingViewPath = selectedPath
                val path = buildViewUrl(currentOrigin, currentDashboardPath, selectedPath, currentUrl)?.plus(vitroView.popUps.hashOn(v.index))
                if (path != null) lastNativeUrl = path
                if (path != null && path != currentUrl) {
                    linkState.followSelectedView(path, ::sameDisplayedView)
                    currentUrl = path
                    host.onLocationChange(path)
                }
            }
            vitroView.onAssist = { listen, pipeline ->
                if (!disposed && nativeActive && (ownsRoute() || rereads())) {
                    currentUrl?.let { assist.open(it, listen, pipeline, client) }
                }
            }
            vitroView.bindFrontend(::reload, { currentUrl }, { (displayedDashboard ?: rereading)?.second }, { if (nativeActive && ownsRoute()) moveOnPage(it) }, fallback.lockedDown) { visit ->
                val again = visit.action != null && rereads()
                if (disposed || !nativeActive || !(ownsRoute() || again)) return@bindFrontend
                val v = visit.view.takeUnless { again }
                if ((visit.action in HeaderActions.adminOnly || visit.action in HeaderActions.addItems) &&
                    client?.currentUser?.optBoolean("is_admin") != true) return@bindFrontend
                if (!visit.actsOn(currentDashboardPath, v?.path)) return@bindFrontend
                val path = v?.let { it.path ?: it.index.toString() }.orEmpty()
                val url = (if (again) currentUrl?.let(FrontendLinks::withoutFragment) else buildViewUrl(currentOrigin, currentDashboardPath, path, currentUrl)) ?: return@bindFrontend
                toolbarVisit = visit.headerHandoff(url, vitroView)
                leaveNativeDashboard()
                linkState.popUpView = if (visit.popUpOnly) visit.linkUrl?.let(FrontendLinks::withoutFragment) else null
                val target = visit.target(url)
                if (visit.dialog != null) {
                    currentUrl?.let(history::rememberPage)
                    handBack.openDialog(url, target, visit.moreInfo, currentUserId())
                }
                currentUrl = target
                if (v == null) openInFallback(target, wholeDashboard(visit.decision.reason), title = visit.action?.opens)
                else openInFallback(target, VitroDrawing.frontend(v, visit.decision.reason), v.index, visit.title(vitroView),
                    decision = if (visit.action == null && visit.dialog == null && !visit.popUpOnly) visit.decision else null)
            }
            // One chronological history for back: a tab tap goes in it like a load does.
            vitroView.onTabNavigation = { linkState.clearPending(); currentUrl?.let(vitroView.popUps::plain)?.let(history::rememberPage) }
            vitroView.pageBack = { backInHistory() }
            vitroView.hasPageBack = { history.any { it != currentUrl } }
            // Sidebar requirements belong to the signed-in user, across dashboard config changes.
            vitroView.sidebar.onEntitiesChanged = {
                main.post { if (!disposed && displayedDashboard != null) entities.onSidebarEntitiesChanged() }
            }
            vitroView.sidebar.appRows = host::sidebarRows
            vitroView.bindSidebar(
                client = { client }, displayed = { (displayedDashboard ?: rereading)?.second },
                root = { currentDashboardPath?.takeUnless { it == NO_DASHBOARD } },
            ) show@{ action ->
                val url = currentUrl ?: return@show
                if (disposed || fallbackInFront() || !(nativeActive || NativePanels.isOpen(vitroView))) return@show
                leaveNativeDashboard()
                toolbarVisit = HeaderHandoff(url, action)
                openInFallback(url, VitroDrawing.NOT_A_DASHBOARD_PAGE, title = action.opens)
            }
            vitroView.onThemeResolved = {
                val message = vitroView.themeCatalog.hostThemeMessage(vitroView.headerTheme())
                main.post { host.onPortMessage(port, message) }
            }
            vitroView.currentUserId = { currentUserId() }
            vitroView.haOrigin = { currentOrigin }
            vitroView.entityReason = { v -> VitroDrawing.EVERY_ENTITY.takeIf {
                client?.everyEntityTooLarge == true && (CardRouter.followsAllEntities(v) || v.index in shelf.walkedViews) } }
            vitroView.walkGen = { walkGeneration }
            main.post { host.onConnect(port) }
        }

        // A dashboard still visible while another loads no longer owns the page.
        private fun ownsRoute() = displayedDashboard == (currentOrigin to currentDashboardPath)

        override fun load(url: String) = loadPage(url, PageVisit.LOAD)
        override fun startOf(url: String): String? = root.startOf(url)

        /** The address of the view on screen changes, as `location.hash` does: nothing loads. */
        private fun moveOnPage(url: String) { currentUrl = url; lastNativeUrl = url; host.onLocationChange(url) }

        private fun loadPage(url: String, visit: PageVisit, keepPending: Boolean = false) {
            // A navigation queued before the activity went away: a new client here would outlive the page.
            if (disposed) return
            // A path (`/history`) is one on Home Assistant: no engine loads a bare path, and the legacy one's lockdown
            // refuses it for its missing origin. The core sends URLs; a path that reaches here goes on HA's origin too.
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                val resolved = FrontendUrls.resolve(url, currentOrigin ?: settings(activity.applicationContext).dashboard)
                if (resolved == null) {
                    Log.w(logTag, "Not a URL, nor a path on a known Home Assistant: nothing loads")
                    return
                }
                if (resolved != url) return loadPage(resolved, visit, keepPending)
            }
            host.redirect(url)?.let { return if (it == "about:blank") Unit else loadPage(it, visit, keepPending) }
            root.open(url)?.takeIf { addressPath(it).isNotEmpty() }?.let { return loadPage(it, visit, keepPending) }
            if (visit != PageVisit.LOAD && sameDocumentFragment(currentUrl, url) && nativeActive && ownsRoute() &&
                !fallbackInFront() && vitroView.webViewIndex == null && currentUrl == lastNativeUrl && !isWebView(url)) {
                moveOnPage(url)
                vitroView.run { dashboard?.views?.getOrNull(currentViewIndex)?.let { popUps.follow(it, url) } }
                return
            }
            assist.close(); dev.glassworks.engine.vitro.ui.OpenWindows.leave(vitroView)
            // Another Home Assistant, or another sign-in on this one, is no step within it: nothing is sent to either.
            vitroView.popUps.leave(url, (displayedDashboard ?: rereading)?.second,
                runs = client != null && OAuth.origin(url) == currentOrigin && sameSignIn(vitroView.session?.signIn))
            val prevUrl = linkState.urlForHistory(currentUrl?.let(vitroView.popUps::plain), fallbackInFront(), handBack.active, history.lastOrNull(), ::sameDisplayedView); firstReady.clear()
            handBack.clear()
            recorder.cancelMount()
            vitroView.sidebar.close()
            finishToolbarVisit()
            val dash = LovelaceParser.isDashboardUrl(url) && panelHome.onPanelsHa(url) && !frontendPanel(url) && !webStrategy(url) &&
                !HomeDashboardStrategy.webOnly(url, client?.haConfig?.takeIf { OAuth.origin(url) == currentOrigin })
            val pageUrl = linkState.begin(url, dash, FrontendLinks.canEdit(url, currentOrigin, client), keepPending)
            if (visit != PageVisit.REPLACE) prevUrl?.let { if (it != pageUrl) history.rememberPage(it) }
            currentUrl = pageUrl

            NativePanels.forgetBrowsedIfGone(vitroView, currentUrl, history)
            NativePanels.closeUnlessItMoves(vitroView, url)
            // Only the panel's own Home Assistant has dashboards; `?edit=1` opens HA's editor directly.
            if (!dash || linkState.editView != null) {
                leaveNativeDashboard()
                if (visit != PageVisit.WEB && linkState.editView == null && panelHome.onPanelsHa(url) && openNativePanel(url)) return
                openInFallback(if (dash) url else root.frontend(url, client != null), VitroDrawing.NOT_A_DASHBOARD_PAGE)
                return
            }

            showVitroLayer()
            val origin = OAuth.origin(pageUrl) ?: run {
                leaveNativeDashboard()
                openInFallback(url, VitroDrawing.NOT_A_DASHBOARD_PAGE)
                return
            }
            val returning = !nativeActive && firstPaintReported && origin == currentOrigin && client != null
            nativeActive = true
            val (dashPath, viewPath) = root.route(pageUrl)
            clarity.follow(origin, dashPath, viewPath)
            pendingViewPath = viewPath
            host.onPageStart(pageUrl)
            host.onLocationChange(pageUrl)
            // While the browser was in front it owned connection reports. The cached socket may have changed.
            if (returning) {
                reportedConnection = null
                reportConnection(haConnected)
            }

            // A new sign-in on the same origin is seen by the token check ([signInChanged]).
            if (origin == currentOrigin) client?.refreshToken(force = false) {}
            // Edited while HA's page was up: from what HA answered then, never the views from before it.
            edited.newer(url)?.takeIf { origin == currentOrigin && client != null }?.let { newer ->
                shelf.evict(origin, dashPath)
                frontendDashboards.edited(origin to dashPath)
                currentDashboardPath = dashPath
                client?.claimDashboard(dashPath)
                return configured(dashPath, newer)
            }
            // Same HA origin + same dashboard already shown -> instant in-memory view switch! The shown config's own key
            // counts, not the last request's: that one may still be loading while the old dashboard is on screen.
            if (origin == currentOrigin && displayedDashboard == (origin to dashPath) && vitroView.dashboard != null && client != null) {
                // Back to the dashboard on screen: a request for another one still on its way no longer owns the page.
                currentDashboardPath = dashPath
                val previousNative = lastNativeUrl
                lastNativeUrl = pageUrl // its config is on screen already
                client?.claimDashboard(dashPath)
                vitroView.navigateToView(viewPath, freshVisit = visit != PageVisit.LOAD)
                // A view Vitro doesn't draw left for the fallback, which signals ready itself. It's no return target:
                // the way back from it is the native view before it.
                if (nativeActive) readyWhenBuilt("view") else lastNativeUrl = previousNative
                return
            }

            currentDashboardPath = dashPath
            if (origin == currentOrigin && client != null) {
                if (shelf.tryRestore(origin, dashPath, viewPath, pageUrl, rereading != null || rebuildNextConfig)) return
                client?.fetchDashboard(dashPath)
                return
            }

            // New HA origin or new sign-in: start (or restart) the native WebSocket data plane, and drop the old views.
            val nextSignIn = signInNumber?.invoke()
            if (origin != currentOrigin) {
                if (vitroView.session?.haBase != origin || vitroView.session?.signIn != nextSignIn) changeSession(sessionFor(origin, nextSignIn))
                forgetServer()
            } else if (vitroView.session?.signIn != nextSignIn) {
                changeSession(sessionFor(origin, nextSignIn))
            }
            currentOrigin = origin
            // The sizes this Home Assistant's island cards gave before: the first masonry build places them once.
            IslandCardSizes.useStore(HaPageData.cacheDir(vitroView.context), origin)
            displayedDashboard = null
            firstPaintReported = false
            reportedConnection = null
            vitroView.showStatus(T("vitro.connecting"))
            entities.reset(keptStates = store.all().isNotEmpty())
            client?.close()
            store.resetSnapshot() // what the last client was told is no answer to this one
            val generation = retireClient()
            pageSignIn = nextSignIn
            // Said once per client: the client asks for its token again every 30 s.
            val withheldLogged = java.util.concurrent.atomic.AtomicBoolean(false)
            val signInWatch = if (signInNumber == null) VitroSignIn.Watch() else null
            if (!signInRetry) refused.forget()
            val refusals = refused.Client()
            val listener = WsListener(generation, origin, dashPath, refusals)
            val wsClient = HaDashboardClient(
                haBase = origin,
                tokenProvider = VitroSignIn.clientTokens(
                    origin = origin, provider = refusals.wrap(tokenProvider), tokenAllowed = { panelHome.tokenAllowed(origin) },
                    onWithheld = { if (withheldLogged.compareAndSet(false, true)) Log.w(logTag, "Not sending the Home Assistant token to a dashboard on another origin than the panel's") },
                    onMovedAway = { Log.w(logTag, "Dropping a token that arrived after the panel moved to another Home Assistant") },
                    isCurrent = { generation == clientGeneration }, signInNumber = signInNumber, watch = signInWatch, clientSignIn = nextSignIn, warm = listener.warm,
                    onValid = { tok, sn ->
                        VitroCardContext.noteToken(tok)
                        val changed = cachedSession?.first != origin || cachedSession?.second != tok || cachedSession?.third != sn
                        cachedToken = tok; cachedSession = Triple(origin, tok, sn)
                        if (changed) tokenWatchers.forEach { runCatching { it() } }
                    },
                    onClearSession = { cachedToken = null; cachedSession = null },
                    onSignInChanged = { main.post { if (generation == clientGeneration && !disposed) signInChanged() } },
                    onSignedOut = { sn ->
                        main.post {
                            if (generation == clientGeneration && !disposed && (signInNumber == null || sn == null || sn == signInNumber.invoke())) signedOut(origin)
                        }
                    },
                    onDenied = { sn ->
                        main.post {
                            if (generation == clientGeneration && !disposed && (signInNumber == null || sn == null || sn == signInNumber.invoke())) clearForSignOut(origin)
                        }
                    },
                ),
                store = store,
                connect = socketFactory,
                listener = listener,
                keepAliveMs = keepAliveMs,
                configRetryMs = configRetryMs,
                signIn = nextSignIn,
                deferUntilFirstPaint = true,
            )
            listener.ownClient = wsClient
            wsClient.onEntitySnapshotsSettled = {
                main.post { if (generation == clientGeneration && !disposed) entities.onSnapshotsSettled() }
            }
            client = wsClient
            follows.source = wsClient::followWhile
            configured = listener::onDashboardConfig
            // Islands holding the registries keep them, now from this Home Assistant.
            if (registryFeed.held) registryFeed.attach()
            wsClient.start(dashPath)
            if (vitroView.drawnLocale != null) main.post { vitroView.onceStill { if (!disposed) vitroView.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording) } }
        }

        /**
         * Reload dashboard (the panel menu, Manage, Home Assistant's button). On a fallback page it's the way back to
         * the native dashboard view the page last showed (else the one the panel is set to), in place of that page in
         * the history: Back from there doesn't return to it. Only with no native dashboard at all does the fallback
         * page reload itself.
         */
        override fun reload() {
            assist.close()
            shelf.reset()
            // Dashboards that failed to read and islands given up after crashes are tried again (#1549), each island once (#1826).
            frontendDashboards.reload(currentOrigin, ::panelListed)
            vitroView.retryIslandGiveUps()
            val activeFallback = fallbackPage
            if (activeFallback != null && fallbackInFront()) {
                handBack.cancelContinuation()
                // The page itself too: Reload tries a dashboard whose config failed natively again.
                val target = start.returnTarget(orThePage = true)
                if (target == null) {
                    activeFallback.reload()
                    return
                }
                currentUrl = null
                // Back from the dashboard goes where the page was before it, not to the dashboard again.
                if (history.lastOrNull() == target) history.removeLast()
                load(target)
                return
            }
            // Asked for: the dashboard is built again even if its config is the same.
            rebuildNextConfig = true
            client?.fetchDashboard(currentDashboardPath) ?: currentUrl?.let(::load)
        }

        /** The next config is built even when it's the one on screen (a reload the user asked for). */
        private var rebuildNextConfig = false

        // As goBack: from a fallback page, only an entry Vitro draws is a step back (backToNative). A subview always has
        // one (subviewBack), and the page on screen is none (backInHistory).
        override val canGoBack: Boolean
            get() = if (fallbackInFront()) fallbackPage?.canGoBack == true || leadsBack()
            else assist.showing || vitroView.sidebar.open || vitroView.header.menu.open || vitroView.openSheet != null || vitroView.popUps.showing ||
                vitroView.onSubview || vitroView.header.hasBackArrow || history.any { it != currentUrl }

        /**
         * Home: the dashboard as a new start. Vitro's history goes, so Back on it doesn't reopen the page Home left (or
         * one HA's router sent to its Home panel on the way).
         */
        override fun loadHome(url: String) {
            if (disposed) return
            history.clear()
            currentUrl = null
            load(url)
        }

        override fun loadInstead(url: String) {
            currentUrl = null
            if (history.lastOrNull()?.let { sameDisplayedView(url, it) } == true) history.removeLast()
            load(url)
        }

        override fun goBack() {
            if (assist.close()) return
            HaFieldFocus.leaveIn(container) // as a tap on the header's arrow does
            recorder.cancelMount()
            val activeFallback = fallbackPage
            if (activeFallback != null && fallbackInFront()) {
                handBack.cancelContinuation()
                // Home Assistant's page first (not while it loads: Back cancels), within its own history (the fallback starts over for each page Vitro
                // sends it, so that history is this visit's alone). Then where the page came from: Vitro's history,
                // or the native dashboard when there is none (the panel started on that page).
                if (activeFallback.canGoBack && curtain.step != HandoffCurtain.Step.OPENING) {
                    activeFallback.goBack()
                    // HA can have an empty history entry while importing More Info. Leave it in one press.
                    if (!handBack.opening) return
                }
                toolbarVisit?.let { loadPage(it.returnUrl, PageVisit.REPLACE); return }
                // Then the view Vitro drew before it: a page HA's frontend drew on the way (another page opened, a
                // dashboard with no config, a route HA's router replaced with its default panel) is no step back, or
                // Back would walk the panel through HA's pages, and land on one that strands it.
                if (!backToNative()) (linkState.returnView ?: start.returnTarget())?.let { target ->
                    currentUrl = null // the page the panel started on isn't a step to come back to
                    load(target)
                } ?: curtain.reveal() // nowhere to cancel to: HA's page, as far as it is
                return
            }
            if (vitroView.sidebar.close() || vitroView.header.menu.close() || vitroView.backFromMoreInfo() || vitroView.popUps.close()) return
            // A subview goes back as HA's arrow does, shown or not: a kiosk hides it with the header (#1001).
            // Over the native History panel, Back leaves the panel (its own entry) first, not the subview under it.
            if (!NativePanels.isOpen(vitroView) && vitroView.subviewBack { path -> navigateInPlace(path, replace = true) }) return
            // Every view change (load or tab) is in [history], so it alone says where back goes. The view's own back
            // stack mirrors it, and replaying that after the history would revisit views already gone back through.
            if (!backInHistory() && !NativePanels.isOpen(vitroView)) vitroView.header.back()
        }

        /**
         * True when Vitro draws [url] itself: a dashboard of the panel's Home Assistant that has a config, on an origin
         * java.net.URI reads ([load] sends the others to HA's frontend).
         */
        private fun drawsNatively(url: String): Boolean =
            LovelaceParser.isDashboardUrl(url) && OAuth.origin(url) != null && panelHome.onPanelsHa(url) && !isWebDashboard(url)

        /**
         * Back from a fallback page: the latest entry of the page's history Vitro draws itself, the pages HA's frontend
         * drew after it dropped. False when there is none.
         */
        private fun backToNative(): Boolean {
            while (history.isNotEmpty()) {
                val prev = history.removeLast()
                if (!drawsNatively(prev) && !(panelHome.onPanelsHa(prev) && NativePanels.browsed(vitroView, prev))) continue
                currentUrl = null // don't push onto history again
                load(prev)
                return true
            }
            NativePanels.forgetBrowsedIfGone(vitroView, currentUrl, history)
            return false
        }

        /** Loads the previous entry of the page's history; false when there is none. */
        private fun backInHistory(): Boolean {
            // The page on screen is no step back (a subview's `back_path` replaced the subview with the view before it).
            while (history.isNotEmpty() && history.last() == currentUrl) history.removeLast()
            if (history.isEmpty()) return false
            val prev = history.removeLast()
            currentUrl = null // don't push onto history again
            load(prev)
            return true
        }

        override fun restart() {
            fallbackPage?.let {
                it.restart()
                fallbackFresh = true
            }
            // The island server stays up: a locked-down fallback allows its port, and only it, for the process.
            follows.settle()
            retireClient()
            client?.close(); client = null
            vitroView.clearHomeViews(); clearTransientState(); displayedDashboard = null
            currentUrl?.let { loadPage(it, PageVisit.LOAD, keepPending = true) }
        }

        override fun post(message: JSONObject) {
            if (message.optString("type") == "moreInfo") {
                main.post { frontPage.openMoreInfoInFront(message, vitroView::openMoreInfo) }
                return
            }
            handleFromHost(message)
            fallbackPage?.post(message)
        }

        // The native dashboard stays drawn through a page change (a view switch, another dashboard loading): only the
        // web fallback, a browser, paints a new document's first screen before it's ready.
        override val keepsPageThroughLoad: Boolean get() = !fallbackInFront() || curtain.covering
        override val showsLoading: Boolean get() = curtain.step == HandoffCurtain.Step.OPENING
        override val homeAnswering: String? get() = currentOrigin.takeIf { haConnected } ?: fallbackPage?.homeAnswering

        override fun capture(done: (Bitmap?) -> Unit) = handoff.capture(frontPage, trip, main, done)

        private fun handleFromHost(m: JSONObject) {
            when (m.optString("type")) {
                // Blackout leaves Android resumed. ScreenPolicy reports it and system sleep here.
                "state" -> (m.optJSONObject("state")?.opt("screenOn") as? Boolean)?.let(cameraTalk::setScreenOn)
                "config" -> {
                    val cfg = m.optJSONObject("config") ?: return
                    main.post { vitroView.applyKiosk(cfg) }
                }
                "navigate" -> m.optString("url").takeIf { it.isNotEmpty() }?.let { u ->
                    main.post { loadPage(u, if (m.optBoolean("replace", false)) PageVisit.REPLACE else PageVisit.PUSH) }
                }
            }
        }

        /**
         * Opens [path] (a card's `navigate` or `url` action) on this page. [replace]: HA's `navigate(path, {replace:
         * true})` (`navigation_replace`), so the page it leaves is no step in the history and back skips it.
         */
        private fun navigateInPlace(path: String, replace: Boolean = false) {
            val url = cardActionUrl(currentOrigin, path) ?: return
            loadPage(url, if (replace) PageVisit.REPLACE else PageVisit.PUSH)
        }

        /**
         * Ends the client and what it held of its sign-in (images, service names, registries, and the native History
         * panel, which read that sign-in's recorder); [load] starts another.
         */
        private fun dropClient(base: String) {
            recorder.close()
            NativePanels.close(vitroView)
            VitroCardContext.clearImageCache()
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.ServiceNames.forget(base)
            follows.settle(); entities.reset(); retireClient(); registryFeed.detach()
            client?.close(); client = null
        }

        private fun clearTransientState() {
            cachedToken = null; cachedSession = null
            islandSurfaces.forget(clearFallback = fallbackPage?.view?.visibility != View.VISIBLE) // the last server's islands' surfaces: theirs, not to be kept or shown again
            store.clear()
            VitroCardContext.clearImageCache()
            frontendDashboards.clear(); start.overviewHome = null; root.forget(); edited.forget()
        }

        /** The last session's scripts end with it. Not in [VitroView.session]: a block over the photos has the page's session too, and lets go of it. */
        private fun changeSession(next: VitroSession?) { vitroView.session?.closeScripts(); vitroView.session = next }

        /** Nothing of the last Home Assistant or sign-in carries over; its client closes first, so the clears stick. */
        private fun forgetServer() {
            islandServer.closeStreams()
            if (currentOrigin != null) { vitroView.resetForServer(); dev.glassworks.engine.vitro.data.HaDisplay.reset(); dev.glassworks.engine.vitro.scripts.ScriptCards.forget() }
            vitroView.session?.closeScripts() // once its cards are gone
            currentOrigin?.let { dev.glassworks.engine.vitro.cards.HaConfirmDialog.forgetServer(activity, it) }
            client?.close()
            clearTransientState()
        }

        override fun onSignedOut() { if (!disposed) clearForSignOut(currentOrigin) }

        override fun onSignInChanged() {
            if (!disposed && pageSignIn != null && (signInNumber == null || pageSignIn != signInNumber.invoke())) clearForSignOut(currentOrigin)
        }

        private fun closeDialogs() {
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.closeFor(activity); dev.glassworks.engine.vitro.cards.HaCodeDialog.closeFor(activity)
            dev.glassworks.engine.vitro.ui.OpenWindows.leave(vitroView); dev.glassworks.engine.vitro.cards.LogbookDetailDialog.closeFor(activity)
        }

        /** Drops the active session, views, Assist, fallback, dialogs and back history on sign-out (#4789). */
        private fun clearForSignOut(base: String?) {
            pageSignIn = null
            handBack.clear(); linkState.clear(); history.clear(); toolbarVisit = null; lastNativeUrl = null; currentUrl = null
            NativePanels.forgetBrowsedIfGone(vitroView, null, emptyList())
            assist.close(); firstReady.clear(); clarity.stop(); curtain.finish(runSettle = false)
            fallbackPage?.let { fp -> LoadWhenSized.cancel(fp.view); fp.close(); container.removeView(fp.view) }
            fallbackPage = null; fallbackFront = false; fallbackLocation = null; fallbackFresh = true
            vitroView.visibility = View.VISIBLE; vitroView.dashboardShown = false
            closeDialogs()
            if (base != null) dropClient(base) else { follows.settle(); entities.reset(); retireClient(); registryFeed.detach(); client?.close(); client = null }
            forgetServer(); dev.glassworks.engine.vitro.scripts.ScriptCards.forget(); displayedDashboard = null; currentOrigin = null
        }

        /** The panel signed in again: tear down through the single [clearForSignOut] path, then reconnect. */
        private fun signInChanged() {
            Log.i(logTag, "The panel signed in again; connecting to Home Assistant with the new sign-in")
            val historyPanel = NativePanels.isOpen(vitroView); val reloadUrl = root.asked(currentUrl)
            if (currentOrigin == null) return
            clearForSignOut(currentOrigin)
            if (nativeActive || historyPanel) reloadUrl?.let { loadPage(it, PageVisit.LOAD, keepPending = true) }
        }

        /** Periodic check saw SignedOut while connected (#4789): clear everything and hand off to sign-in. */
        private fun signedOut(base: String) {
            if (fallbackInFront() && FrontendUrls.isAuthorizePage(fallbackLocation ?: currentUrl, base)) {
                follows.settle(); entities.reset(); retireClient(); registryFeed.detach(); client?.close(); client = null
                return
            }
            clearForSignOut(base); host.onLocationChange("$base/auth/authorize")
        }

        /**
         * The page left the native dashboards for the fallback: a dashboard answer still on its way no longer owns
         * the page (it would render, report its location and signal ready behind the fallback).
         */
        private fun leaveNativeDashboard(releaseRest: Boolean = true) {
            root.cancelRemoval()
            assist.close()
            clarity.stop()
            entities.onLeaveDashboard(releaseRest)
            nativeActive = false
            firstReady.clear()
            currentDashboardPath = NO_DASHBOARD
            client?.releaseDashboard()
        }

        /**
         * The dashboard at [urlPath] has no native views any more (a live refresh made it a strategy, or HA has no
         * config for it): if it's the one on screen, its old views are stale, and a later load fetches it again
         * instead of switching to them. A view-level handoff ([VitroView.onWebView]) keeps them: the config is current.
         */
        private fun forgetDisplayed(urlPath: String?) {
            shelf.evict(currentOrigin, urlPath, invalidateDisplayed = true)
            if (displayedDashboard == (currentOrigin to urlPath)) displayedDashboard = null
        }

        /** The dashboard at [urlPath] was edited: a load reads it again, and its header still knows whose it is. */
        private fun readAgain(urlPath: String?) = (currentOrigin to urlPath).let {
            shelf.evict(currentOrigin, urlPath, invalidateDisplayed = true)
            if (it == (displayedDashboard ?: rereading)) {
                displayedDashboard = null
                rereading = it
            }
        }

        private fun showVitroLayer() {
            val left = fallbackInFront()
            labs.native()
            fallbackFront = false; vitroView.cover.webDialog = false // its dialog went with it
            edited.nativeIsBack()
            if (left) container.hideKeyboard()
            vitroView.apply { visibility = View.VISIBLE; dashboardShown = true }
            // The native view fades in over HA's page, which goes once it's in; then its islands' surfaces, which can't
            // fade with it, show again.
            val fp = fallbackPage ?: return curtain.finish().also { islandSurfaces.show(); islandSurfaces.fallbackHidden() }
            LoadWhenSized.cancel(fp.view) // not loaded during the fade back over a page the curtain gave up on (#2884)
            trip.back(left && fp.view.visibility == View.VISIBLE) {
                islandSurfaces.show()
                // Ask while Gecko still has a surface. The native view already covers it.
                if (left) recorder.leave {
                    if (!disposed && !fallbackInFront() && fallbackPage === fp) {
                        fallbackSurfaces.hide(fp.view)
                        fp.view.visibility = View.GONE
                        if (!fallbackFresh) fp.restart()
                        fallbackFresh = true
                        islandSurfaces.fallbackHidden()
                    }
                }
            }
        }

        /** The islands' surfaces, hidden while HA's frontend shows a page ([IslandSurfaces]). */
        private val islandSurfaces = IslandSurfaces()
        private val fallbackSurfaces = IslandSurfaces()

        /**
         * Shows [url] in the fallback engine, as it is: a Home Assistant page loads from Home Assistant, the legacy
         * engine's too (its lockdown allows the dashboard's origin), so the page's WebSocket and its external auth are
         * Home Assistant's own, and its frontend extras (an integration's panel or script) load where HA serves them.
         */
        private fun openInFallback(rawUrl: String, why: ViewDrawing, viewIndex: Int = -1, title: String? = null, decision: WebFallback.Decision? = null) {
            val url = linkState.takeFallbackUrl(rawUrl).also { if (it != rawUrl) currentUrl = it }
            recorder.frontend(url, newDocument = true); shelf.onFallbackUrl(url)
            Log.i(logTag, fallbackLog(url, decision, logParityScreens))
            fallbackLocation = url
            labs.frontend(why, viewIndex)
            val fp = fallbackPage ?: cameraTalk.watch(fallback.open(activity, fallbackHost, backgroundColor)).also { created ->
                fallbackPage = created
                // Under the native view, which covers it while it loads ([HandoffCurtain] raises it).
                container.addView(created.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            // A More-Info sheet doesn't wait behind Home Assistant's page to show again over the dashboard.
            vitroView.closeMoreInfo()
            fallbackFront = true
            // The native view stays over the page until it's ready; then it goes. Its islands, cameras and cards stop as soon
            // as the veil hides them ([HandoffCurtain]), and Android 6 stops showing its islands' surfaces.
            trip.begin(url, title ?: client?.panels()?.takeIf { panelHome.onPanelsHa(url) }?.nameOf(url), curtain.covering || vitroView.visibility == View.VISIBLE && vitroView.dashboardShown,
                cancel = if (leadsBack()) ::goBack else null, beforeFade = { islandSurfaces.hide(vitroView) }, fadeCancelled = { if (vitroView.dashboardShown) islandSurfaces.show() },
                rest = { vitroView.dashboardShown = false; islandSurfaces.hide(vitroView) }) {
                vitroView.visibility = View.GONE
                vitroView.dashboardShown = false
                islandSurfaces.hide(vitroView)
            }
            islandSurfaces.fallbackShowing()
            fp.view.visibility = View.VISIBLE
            fallbackSurfaces.show()
            // Each page Vitro sends the fallback starts with no history: Back goes through this page's own, then Vitro's.
            if (!fallbackFresh) fp.restart()
            fallbackFresh = false
            LoadWhenSized.replace(fp.view) { fp.load(url) } // HA boots at the window's size, not 0×0 (#2884)
        }

        /** HA's frontend has the page, and there's a native view (or the panel's own dashboard) to go back to from it. */
        private fun leadsBack() = toolbarVisit != null || linkState.returnView != null || history.any(::drawsNatively) || start.returnTarget() != null

        /** Whether Vitro draws what [url] opens, now that its dashboard is [config]: not one that is HA's for another reason. */
        private fun drawsEdited(url: String, config: DashboardConfig): Boolean = !HomeDashboardStrategy.webOnly(url, client?.haConfig) &&
            frontendDashboards.why(OAuth.origin(url) to LovelaceParser.parseRoute(url).first) != VitroDrawing.ADMIN_ONLY &&
            vitroView.drawsWith(url, config, currentUserId())

        private val firstReady = FirstScreenReady(
            view = vitroView, post = { main.post(it) },
            later = { ms, run -> Runnable(run).let { r -> main.postDelayed(r, ms); { main.removeCallbacks(r) } } },
            active = { nativeActive && !disposed }, hasClient = { client != null }, onReady = ::signalReady,
        )

        /** Says why the page is ready: now if the view on screen is, else once it is ([FirstScreenReady]). */
        private fun readyWhenBuilt(why: String) = firstReady.whenReady(why)

        private fun openNativePanel(url: String): Boolean = NativePanels.open(vitroView, url, container.width / vitroView.dp,
            origin = currentOrigin.takeIf { client != null }, storage = recorder, allowed = ::panelListed,
            shown = { showVitroLayer(); labs.publish(); host.onPageStart(url); host.onLocationChange(url); signalReady("panel") },
            toFrontend = { openInFallback(it, VitroDrawing.NOT_A_DASHBOARD_PAGE) },
            moved = { p -> FrontendUrls.pathOn(currentOrigin, p)?.let { currentUrl = it; host.onLocationChange(it) } }, back = { goBack() },
        )

        private fun openLinkInFrontend(url: String, reason: String) {
            if (disposed || !nativeActive || !ownsRoute()) return
            val clean = FrontendLinks.withoutQueryParams(url, "more-info-entity-id", "more-info-view", "conversation")
            leaveNativeDashboard()
            currentUrl?.let(history::rememberPage)
            handBack.openDialog(clean, url)
            currentUrl = url
            openInFallback(url, wholeDashboard(reason))
        }

        private fun signalReady(why: String) {
            if (!firstPaintReported) {
                firstPaintReported = true
                host.onFirstPaint()
            }
            client?.onFirstPaint()
            host.onPageStop(true)
            host.onPortMessage(port, JSONObject().put("type", "ready").put("why", why))
            if (nativeActive && !disposed) linkState.deliver(
                vitroView, displayedDashboard, currentUserId(),
                isNative = { nativeActive && !disposed },
                openInFrontend = ::openLinkInFrontend,
            ) { currentUrl?.let { assist.open(it, false, "last_used", client) } }
            if (nativeActive && !disposed && entities.saysEarlyLoss()) reportConnection(false)
        }

        /** The listener of the client of [generation]; once that client is replaced or closed, its calls do nothing. */
        private inner class WsListener(
            private val generation: Int, private val origin: String, firstPath: String?, private val refusals: VitroSignIn.Refused.Client,
        ) : HaDashboardClient.Listener, dev.glassworks.engine.vitro.data.ViewSnapshotListener {
            /** This listener's client, even after the page has replaced or cleared its own. */
            @Volatile var ownClient: HaDashboardClient? = null

            private fun followFirstView(c: HaDashboardClient, urlPath: String?, config: DashboardConfig) {
                if (disposed || urlPath != currentDashboardPath || WebFallback.dashboardReason(config) != null) return
                c.followFirstView(config, pendingViewPath, logTag, vitroView.sidebar.entityIds) { viewIndex, all, first ->
                    entities.armEarlyDeferral(c, config, viewIndex, all, first)
                }
            }

            /** This client's warm start ([firstPath]: the dashboard it was made for, the one the kept config is of). */
            val warm = WarmStart(
                cache = if (warmStart) WarmDashboardCache.of(activity) else null, origin = origin, firstPath = firstPath,
                view = vitroView, current = { generation == clientGeneration && !disposed }, client = { ownClient }, post = ::post,
                viewPath = { pendingViewPath }, follow = { path, config -> ownClient?.let { followFirstView(it, path, config) } },
                show = { path, config -> showConfig(path, config, kept = true) }, currentSignIn = signInNumber,
            )

            private fun dropStaleHome() {
                val shown = vitroView.dashboard?.homeAccess ?: return
                if (!shown.sameRole(ownClient?.currentUser)) { pendingHome = null; vitroView.clearHomeViews(); displayedDashboard = null }
            }

            override fun onAccessKnown() {
                warm.onAccessKnown(currentDashboardPath)
                pageWatchers.forEach { it() } // the panel's name came with them
                post {
                    root.panelsChanged(ownClient, displayedDashboard?.second) { path ->
                        closeDialogs()
                        vitroView.clearDashboardViews()
                        forgetDisplayed(path)
                        if (nativeActive && path == currentDashboardPath) failed(path, VitroDrawing.ADMIN_ONLY, permanent = true)
                    }
                    shelf.evictInaccessible()
                    dropStaleHome()
                    vitroView.refreshHeader()
                    vitroView.nativePanel?.let { it.accessChanged(panelListed(it.sidebarPath)) }
                    if (fallbackInFront()) {
                        linkState.closeIfCannotEdit(currentOrigin, client)?.let(::finishEdit)
                        fallbackLocation?.let { url ->
                            val path = LovelaceParser.parseRoute(url).first ?: return@let
                            if (path !in StrategyPanels.ALL || !panelListed(path)) return@let
                            val key = OAuth.origin(url) to path
                            if (frontendDashboards.failed(key)) {
                                frontendDashboards.edited(key)
                                edited.reconnected(failed = true)
                            } else if (edited.waitsForIdle(url)) {
                                edited.look() // Reconnected before HA answered get_panels.
                            }
                        }
                    }
                }
            }

            /** Runs [block] on the main thread if this listener's client is still the page's. */
            private fun post(block: () -> Unit) {
                main.post { if (generation == clientGeneration) block() }
            }

            /**
             * [post] for what Home Assistant says about the dashboard: in its order, once the kept look is on ([WarmStart.afterLook]).
             * Several can run in one go then, and one before may have replaced the client. After a sign-out the client can be the
             * page's for a moment more.
             */
            private fun answer(block: () -> Unit) = post { warm.afterLook { if (generation == clientGeneration && warm.stillSignedIn()) block() } }

            override fun onViewSnapshot(ids: Set<String>) = post { entities.onSnapshot(ids) }
            override fun onConnected(haVersion: String) {
                Log.i(logTag, "Connected to Home Assistant $haVersion over native WebSocket")
                refusals.signedIn()
                // Another version (an upgrade, or another Home Assistant at the same address): the service names a
                // confirmation keeps are read again, as HA's frontend reads them on its new page.
                dev.glassworks.engine.vitro.cards.HaConfirmDialog.ServiceNames.noteVersion(origin, haVersion)
                // The islands' hass.connection is ready again: their subscriptions start over on this connection.
                connectionIs(true, generation)
                post {
                    signIn.connected()
                    if (nativeActive && firstPaintReported) reportConnection(true)
                    // A new connection tries again the dashboards whose config failed to read on the last one. The one
                    // HA's frontend shows for that reason now goes back to the native view; other fallback pages stay.
                    // Where HA's page is now: the user may have moved on from the failed dashboard inside it.
                    // Not while HA's editor or a dialog is open in it: a reload would lose what the user was doing.
                    val failed = fallbackLocation?.let { frontendDashboards.failed(OAuth.origin(it) to LovelaceParser.parseRoute(it).first) } == true
                    frontendDashboards.retryFailed()
                    edited.reconnected(failed)
                    vitroView.connectionRestored()
                    entities.onConnected(vitroView.currentViewIndex, vitroView.currentViewBuilt)
                }
            }

            override fun onAuthRequired() {
                refusals.handedOff()
                val base = currentOrigin ?: return
                val test = panelHome.isTest(base) && !panelHome.tokenAllowed(base) // asked with no token, and that's the end of it: never the login page
                Log.i(logTag, if (test) "The test dashboard's server lets nobody in without a sign-in, and gets none" else "Home Assistant requires authentication; handing off to sign-in flow")
                post {
                    // Its reader has stopped: a load starts a new client. Still signed in, the page tries again itself.
                    dropClient(base)
                    vitroView.clearHomeViews()
                    displayedDashboard = null
                    if (test) return@post
                    entities.onDisconnected(drawn = firstPaintReported) // the view stays, with states nobody updates
                    host.onLocationChange("$base/auth/authorize")
                    if (panelHome.tokenAllowed(base)) signIn.afterHandoff(tokenProvider) {
                        if (!disposed && nativeActive && client == null && currentOrigin == base) currentUrl?.let { signInRetry = true; try { loadPage(it, PageVisit.LOAD, keepPending = true) } finally { signInRetry = false } }
                    }
                }
            }

            override fun onDashboards(dashboards: List<DashboardSummary>) {
                // The dashboards HA's frontend lists for this user, as the web engine reports them: the client left out
                // an admin-only one for anyone but an administrator.
                post { host.onPortMessage(port, dashboardsMessage(dashboards)) }
            }

            override fun onResources(resources: List<LovelaceResource>) {
                warm.resources(resources)
                post { vitroView.resourcesList = resources }
            }

            override fun onThemes(catalog: ThemeCatalog) {
                warm.themes(catalog)
                post { vitroView.setThemes(catalog) }
            }

            // The islands' hass.user follows it as it arrives, which may be after the token (and after their connect).
            override fun onCurrentUser(user: JSONObject) {
                if (generation == clientGeneration) tokenWatchers.forEach { runCatching { it() } }
                // A view's `visible` follows the user: which tabs show.
                post {
                    dropStaleHome()
                    handBack.userChanged(currentUserId())
                    vitroView.userChanged()
                    if (fallbackInFront()) linkState.closeIfCannotEdit(currentOrigin, client)?.let(::finishEdit)
                }
            }

            // The islands' hass.config follows it: a page made before it arrived has none.
            override fun onConfig(config: JSONObject) {
                if (currentDashboardPath == HomeDashboardStrategy.PANEL) warm.homeRequested()
                post { vitroView.refreshHeader(); root.serverState(config); shelf.evictStaleStrategy() }
                if (generation == clientGeneration) configWatchers.forEach { runCatching { it(config) } }
                post { vitroView.applyThemeConfig(config) }
            }

            override fun storedDefaultPanel() = HaPageStorage.of(activity).items(origin)?.optString("defaultPanel")
            override fun onDefaultPanel(path: String, settled: Boolean, gone: Boolean) = post { if (warm.stillSignedIn()) root.answered(origin, path, settled, gone, warm) { currentDashboardPath } }

            override fun onDevices(devices: JSONArray) { if (generation == clientGeneration) host.tellOwnDevice(devices, origin) }

            override fun onUserTheme(theme: ProfileTheme) {
                warm.userTheme(theme)
                post { vitroView.setUserTheme(theme) }
            }

            override fun onLocaleChanged() {
                post { vitroView.onceStill { if (!disposed) vitroView.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording) } }
            }

            override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) {
                warm.liveConfig(urlPath)
                // Route the cards off the UI thread while the config waits for it to build the view.
                CompatWarmup.start(config, pendingViewPath)
                // A cold start: the view about to be built asks for its states now, not once the main thread gets to it.
                if (generation == clientGeneration) ownClient?.let { followFirstView(it, urlPath, config) }
                answer {
                    if (edited.reread(urlPath, config)) return@answer
                    edited.shown(urlPath)
                    // An older request's answer for a dashboard the page has left must not replace the current one.
                    if (urlPath != currentDashboardPath) return@answer
                    root.cancelRemoval()
                    // A strategy dashboard has no views to draw: HA's frontend generates them, as it does for a
                    // dashboard with no saved config.
                    WebFallback.dashboardReason(config)?.let { reason ->
                        Log.i(logTag, "Vitro doesn't draw $reason; Home Assistant's frontend shows it")
                        warm.forgetDashboard(urlPath)
                        val url = fallbackUrl(urlPath)
                        // Like a dashboard with no config: HA's frontend draws it, so it's no way back to Vitro.
                        frontendDashboards.keep(currentOrigin to urlPath, reason)
                        leaveNativeDashboard(releaseRest = false)
                        forgetDisplayed(urlPath)
                        url?.let { openInFallback(it, wholeDashboard(reason)) }
                        return@answer
                    }
                    if (urlPath != EnergyPanel.PANEL) warm.keepDashboard(urlPath, config)
                    showConfig(urlPath, config, kept = false)
                }
            }

            private var pendingHome: DashboardConfig? = null
            private var savedHomeUrl: String? = null

            // A saved overview adds /overview to a bare Home URL. Keep the original route if the live read fails.
            private fun fallbackUrl(path: String?): String? = homeRoute(path, currentUrl, savedHomeUrl)

            // [config] of [urlPath] on screen: HA's answer, or with [kept] the last start's ([WarmStart]) while nothing is. The
            // config on screen again (a reconnect, an edit undone, a kept one HA confirms) builds nothing.
            private fun showConfig(urlPath: String?, config: DashboardConfig, kept: Boolean) {
                if (config.homeAccess?.matches(ownClient?.currentUser, ownClient?.connection) == false) return
                if (kept && (!nativeActive || urlPath != currentDashboardPath || displayedDashboard != null)) return
                savedHomeUrl = if (kept && urlPath == HomeDashboardStrategy.PANEL) currentUrl else null
                if (kept) Log.i(logTag, "Warm start: the dashboard as kept, until Home Assistant's answer")
                pendingHome = null
                val sameHome = urlPath == HomeDashboardStrategy.PANEL && displayedDashboard == (origin to urlPath)
                val draws = vitroView.session?.stateDraws
                if (sameHome && draws?.fingerOn == true) {
                    pendingHome = config
                    draws.replaceAfterTouch {
                        if (pendingHome === config && generation == clientGeneration && !disposed && nativeActive &&
                            currentDashboardPath == urlPath && displayedDashboard == (origin to urlPath)
                        ) showConfig(urlPath, config, kept = false)
                    }
                    return
                }
                val forced = !kept && rebuildNextConfig
                if (!kept) rebuildNextConfig = false
                val shown = vitroView.dashboard
                if (!forced && displayedDashboard == (currentOrigin to urlPath) && shown != null &&
                    config.source != null && config.source == shown.source
                ) {
                    if (!kept) shelf.configConfirmed = true
                    client?.dashboardShown()
                    entities.onUnchangedConfigShown(vitroView.currentViewIndex, vitroView.currentViewBuilt)
                    // Only while the native view owns the page (a view HA's frontend draws signalled ready itself).
                    if (nativeActive) readyWhenBuilt("vitro")
                    return
                }
                val anotherDashboard = displayedDashboard != (currentOrigin to urlPath)
                shelf.beforeConfigSwap(displayedDashboard, config, pendingViewPath, anotherDashboard, rereading != null || forced, kept)
                displayedDashboard = currentOrigin to urlPath
                // It has a config now (made in HA since it failed): Vitro's to draw again.
                frontendDashboards -= currentOrigin to urlPath
                if (urlPath == null) start.overviewHome = null
                // Shown natively: a return target now (onViewSelected then narrows it to the view on screen).
                val previousNative = lastNativeUrl
                currentUrl?.let { lastNativeUrl = it }
                // A new config builds new islands; they ask again for what they read.
                entities.onDashboardConfig(anotherDashboard)
                // Another dashboard: the view last built was the old one's, until this one's first is. A new config of the
                // same one keeps it until the view is built again, so Labs doesn't blink "Nothing on screen yet".
                if (anotherDashboard) {
                    dev.glassworks.engine.vitro.ui.OpenWindows.leave(vitroView) // what was opened on the old one meanwhile
                    labs.forgetNative()
                    vitroView.popUps.reset()
                    vitroView.viewCache.forgetViewState()
                }
                if (!anotherDashboard) vitroView.keptViews.rememberAll()
                vitroView.setDashboard(config, pendingViewPath)
                vitroView.dashboard?.views?.getOrNull(vitroView.currentViewIndex)?.let { client?.noteVisibleView(it) }
                labs.publish()
                // A kept config isn't HA's answer (a refetch skipped meanwhile is still owed), but it's delivered as one for
                // HA's panel changes to check again (panels_updated before HA's answer): its fetch stays on its way.
                if (kept) client?.claimDashboard(urlPath) else client?.dashboardShown()
                // The view it opens may have gone to the fallback ([VitroView.onWebView]), which signals ready; then
                // it's no return target, and the native view before it stays the way back.
                if (nativeActive) readyWhenBuilt("vitro") else lastNativeUrl = previousNative
            }

            override fun onDashboardEdited(urlPath: String?) = answer { shelf.evict(currentOrigin, urlPath, invalidateDisplayed = true).also { edited.updated(urlPath) } }
            override fun onHomeSettings(settings: JSONObject, version: HomeWelcomeRead.Answer?) = answer { warm.homeWelcome(vitroView.header.welcome.homeSettings(settings, version)) }
            override fun homeVersionWanted() = !warm.homeVersionKept && vitroView.header.welcome.versionWanted
            override fun onEnergyPrefs(prefs: EnergyPrefs) = answer { if (currentDashboardPath == EnergyPanel.PANEL) vitroView.session?.updateEnergyPrefs(prefs, entities::retainRuntime) }

            private fun missing(path: String, why: String) {
                val c = ownClient ?: return
                root.removed(currentUrl ?: return, path, c, displayedDashboard == (origin to path), current = {
                    !disposed && nativeActive && client === c && currentDashboardPath == path && warm.stillSignedIn()
                }) { browser ->
                    forgetDisplayed(path)
                    fun gone(url: String) = OAuth.origin(url) == origin && LovelaceParser.parseRoute(url).first == path
                    history.removeAll(::gone)
                    lastNativeUrl = lastNativeUrl?.takeUnless(::gone)
                    if (browser != null) {
                        currentUrl = browser
                        linkState.clearPending()
                        leaveNativeDashboard(releaseRest = false)
                        openInFallback(browser, wholeDashboard(why))
                    }
                }
            }

            override fun onDashboardRefused(urlPath: String?) {
                warm.forgetDashboard(urlPath)
                answer { failed(urlPath, VitroDrawing.ADMIN_ONLY, permanent = true) }
            }

            override fun onDashboardConfigFailed(urlPath: String?, code: String) {
                Log.w(logTag, "Home Assistant didn't give the dashboard config for ${if (urlPath == null) "the default dashboard" else "…"}: ${logDashboardError(code)}")
                if (code == HaDashboardClient.DISCONNECTED || code == HaDashboardClient.SEND_FAILED) return
                warm.configFailed(urlPath, code)
                val none = code == HaDashboardClient.CONFIG_NOT_FOUND
                answer { failed(urlPath, if (none) VitroDrawing.NO_CONFIG else VitroDrawing.configFailed(code), none) }
            }

            private fun failed(path: String?, why: String, permanent: Boolean) {
                shelf.evict(currentOrigin, path, invalidateDisplayed = true)
                warm.forgetDashboard(path) // again: an answer that waited may just have kept it
                val pageStays = edited.failedAgain(path)
                if (!pageStays) {
                    if (path != currentDashboardPath) return
                    if (permanent && path != null && root.unavailable(client, path)) return missing(path, why)
                }
                // HA's page shows an unreadable first load, or draws a built-in panel itself.
                if (permanent) frontendDashboards.keep(currentOrigin to path, why) else frontendDashboards.fail(currentOrigin to path, why)
                if (pageStays) return
                val url = fallbackUrl(path)
                leaveNativeDashboard(releaseRest = false)
                forgetDisplayed(path)
                url?.let { openInFallback(it, wholeDashboard(why)) }
            }

            // As HA's frontend: Overview's route replaced with the Home panel's, which Vitro draws, and Back and Reload go to (#1855).
            override fun onSentToHomePanel(urlPath: String?) = warm.forgetDashboard(urlPath).also {
                answer {
                    shelf.evict(currentOrigin, urlPath)
                    warm.forgetDashboard(urlPath)
                    if (urlPath != currentDashboardPath) return@answer edited.unread(urlPath)
                    start.overviewHome = currentOrigin
                    currentUrl?.let(HomeDashboardStrategy::sentHome)?.let {
                        loadPage(it, PageVisit.REPLACE, keepPending = true)
                        warm.homeRequested()
                    }
                }
            }

            override fun onDisconnected(reason: String) {
                Log.w(logTag, "HA WebSocket disconnected: ${forLog(reason)}")
                connectionIs(false, generation)
                post {
                    shelf.reset()
                    root.cancelRemoval()
                    pendingHome = null
                    entities.onDisconnected(drawn = firstPaintReported)
                    if (firstPaintReported) {
                        if (nativeActive) reportConnection(false)
                    } else if (nativeActive) {
                        // Only the native dashboard's own load fails: the host is shared with the fallback page,
                        // which may have loaded (or be loading) normally.
                        host.onPageStop(false)
                    }
                }
            }

            override fun onEveryEntityTooLarge() {
                Log.w(logTag, "Home Assistant's states are too large to follow at once: views that need every entity open in its frontend")
                post { shelf.evictFollowsAll().also { vitroView.leaveForFrontend() } }
            }

            /** HA's toast for a failed service call, over the dashboard and any sheet, as HA's page shows it. */
            override fun onServiceCallFailed(message: String) = post {
                if (!disposed) vitroView.showToast(HaToast.serviceFailure(message))
            }
        }
    }

    companion object {
        const val VERSION_NAME = "Vitro 0.0.1 (experimental)"

        /** How long a view's first build waits for its first states. */
        private const val FIRST_STATES_WAIT_MS = 1_000L

        /**
         * How long a first build waits for the Lovelace resources: as long as Bubble Card's modules check may take
         * ([dev.glassworks.engine.vitro.data.BubbleModules.probe]'s own timeouts), after two WebSocket round trips.
         */
        private const val FIRST_RESOURCES_WAIT_MS = 6_000L

        /** The dashboard path while the fallback shows a non-dashboard page: no real path equals it. */
        private const val NO_DASHBOARD = "\u0000fallback"
    }
}
