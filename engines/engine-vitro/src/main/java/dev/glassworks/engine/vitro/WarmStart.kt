/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.util.Log
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/**
 * One client's warm start ([WarmDashboardCache]): what the page draws from the last start's answers before Home
 * Assistant answers, and the write-through of the live answers for the next start. The engine's listener makes one per
 * client and calls it from its callbacks; with [cache] null (the warm start off) it keeps and draws nothing.
 *
 * - The cache is read once, at the client's first token ([signedIn]), on the cache's thread.
 * - The kept look (themes, the user's theme choice, resources) goes on [view] at once, unless the live answer came
 *   first. A live dashboard that's here before it waits for it, shortly ([afterLook]).
 * - Home waits for the live user, role, release and panel before reading a saved layout, even on a redirect.
 * - A saved Lovelace config routes its cards and picks the entities to follow at once ([follow]), and goes on
 *   screen ([show]) only once Home Assistant has said who the user is and which panels they have
 *   ([HaDashboardClient.Listener.onAccessKnown]), if the user may open it and it is still one of their panels. The view
 *   still waits for its live states.
 */
internal class WarmStart(
    private val cache: WarmDashboardCache?,
    private val origin: String,
    /** The dashboard the client was made for: the one the kept config is of. */
    private val firstPath: String?,
    private val view: VitroView,
    /** Whether the client is still the page's (and the page not disposed). Any thread. */
    private val current: () -> Boolean,
    private val client: () -> HaDashboardClient?,
    /** Runs a block on the main thread while the client is still the page's. */
    private val post: (() -> Unit) -> Unit,
    /** The view path the page opens (its cards are routed first, [CompatWarmup]). */
    private val viewPath: () -> String?,
    /** Follows the kept config's first view's entities, as a live config's are. Cache thread. */
    private val follow: (String?, DashboardConfig) -> Unit,
    /** Puts the kept config on screen if nothing is there yet and HA's answer hasn't come. Main thread. */
    private val show: (path: String?, config: DashboardConfig) -> Unit,
    /** Process-wide current sign-in number, when tracked; a mismatch drops every warm-start read and write. */
    private val currentSignIn: (() -> Long)? = null,
) {
    /** The sign-in this client's answers are kept under, once its token came; null keeps nothing. */
    @Volatile private var key: WarmDashboardCache.Key? = null
    @Volatile private var boundSignIn: Long? = null
    @Volatile private var invalidated = false
    private val asked = AtomicBoolean(false)
    private val askedHome = AtomicBoolean(false)
    @Volatile private var liveHome = false

    internal fun stillSignedIn(): Boolean {
        if (invalidated) return false
        val expected = boundSignIn ?: return true
        val now = currentSignIn?.invoke() ?: return true
        return expected == now
    }

    /** The kept config of [firstPath], read and parsed, until HA has said whether this user may open it. */
    private val config = AtomicReference<Pair<String?, DashboardConfig>?>(null)

    /** Home Assistant answered for [firstPath]'s config (with it, a refusal or an error): the kept one is late. */
    @Volatile var liveConfigIn = false
        private set

    // Which live answers came: a kept one read after them doesn't replace them.
    @Volatile private var liveThemes = false
    @Volatile private var liveUserTheme = false
    @Volatile private var liveResources = false

    /**
     * [token] is this client's: its sign-in names the warm start (another account on the same Home Assistant never reads
     * this one's), which is read now, once per client. Any thread.
     */
    private fun signedIn(token: String) {
        val cache = cache ?: return
        val k = WarmDashboardCache.Key.of(origin, VitroCardContext.tokenSignIn(token))
        key = k
        if (k == null || !asked.compareAndSet(false, true)) return
        reading = true
        cache.load(k, firstPath, ::loaded)
    }

    /**
     * Every answer of the token provider: who signs in decides which warm start is this client's and where its answers
     * go ([signedIn]); with no token or a different sign-in number, nothing more is kept. Any thread.
     */
    fun token(token: String?, signIn: Long? = null) {
        if (token == null) {
            invalidated = true
            key = null
            return
        }
        if (invalidated) return
        val existing = boundSignIn
        if (existing != null && signIn != null && existing != signIn) {
            invalidated = true
            key = null
            return
        }
        if (signIn != null && currentSignIn != null && currentSignIn.invoke() != signIn) {
            invalidated = true
            key = null
            return
        }
        if (existing == null && signIn != null) boundSignIn = signIn
        signedIn(token)
    }

    /** HA said who the user is and which panels they have ([HaDashboardClient.Listener.onAccessKnown]). */
    fun onAccessKnown(path: String?) {
        if (path == HomeDashboardStrategy.PANEL) homeRequested() else take()
    }

    private fun currentAccount(): HomeAccess? {
        val c = client() ?: return null
        return HomeAccess(c.currentUser, c.connection ?: return null)
    }

    private fun homeKey(account: HomeAccess?): WarmDashboardCache.Key? {
        if (!stillSignedIn()) return null
        val signIn = key ?: return null
        val c = client() ?: return null
        if (!current() || !c.accessKnown() || c.panels()?.components?.get(HomeDashboardStrategy.PANEL) != "home") return null
        return signIn.home(c, account ?: return null)
    }

    private fun readableHome(account: HomeAccess): WarmDashboardCache.Key? {
        val config = client()?.haConfig ?: return null
        if (config.optString("state") != "RUNNING" || config.optBoolean("recovery_mode")) return null
        return homeKey(account)
    }

    /** Also called after HA redirects a missing default dashboard to Home on the existing client. */
    fun homeRequested() {
        val cache = cache ?: return
        if (liveHome || askedHome.get()) return
        val account = currentAccount() ?: return
        val scope = readableHome(account) ?: return
        if (!askedHome.compareAndSet(false, true)) return
        fun stillAllowed(): Boolean {
            if (liveHome) return false
            if (readableHome(account) == scope) return true
            // A new access answer may already have arrived while this read held the slot.
            askedHome.set(false)
            homeRequested()
            return false
        }
        cache.loadHome(scope) { kept ->
            if (!stillAllowed() || kept == null) return@loadHome
            CompatWarmup.start(kept, viewPath())
            follow(HomeDashboardStrategy.PANEL, kept)
            post { if (stillAllowed()) show(HomeDashboardStrategy.PANEL, kept.copy(homeAccess = account)) }
        }
    }

    // ---- Live answers: written through, and the kept ones they make late ----

    fun themes(catalog: ThemeCatalog) {
        liveThemes = true
        keep { putThemes(it, catalog) }
    }

    fun userTheme(theme: ProfileTheme) {
        liveUserTheme = true
        keep { putUserTheme(it, theme) }
    }

    fun resources(resources: List<LovelaceResource>) {
        liveResources = true
        keep { putResources(it, resources) }
    }

    /** The last start kept the version the home was set up with, which is on its way to Home's welcome: nobody has to ask for it. */
    @Volatile var homeVersionKept = false
        private set

    /** What Home's welcome needs to know before Home Assistant answers ([dev.glassworks.engine.vitro.ui.HomeWelcome]). */
    fun homeWelcome(known: JSONObject) = keep { putHomeWelcome(it, known) }

    /** Home Assistant's root opens the panel at [path] ([RootPanel]). */
    fun rootPanel(path: String) = keep { putRoot(it, RootPanel.name(origin), path) }

    /** HA's answer for [urlPath]'s config is in: the kept one of it is late. */
    fun liveConfig(urlPath: String?) {
        if (urlPath == firstPath) liveConfigIn = true
        if (urlPath == HomeDashboardStrategy.PANEL) liveHome = true
    }

    /** Derive the key from the layout that was actually generated, even if another user has since connected. */
    fun keepDashboard(urlPath: String?, config: DashboardConfig) {
        if (urlPath == HomeDashboardStrategy.PANEL) {
            val account = config.homeAccess ?: return
            val home = homeKey(account) ?: return
            if (home == readableHome(account)) cache?.putHome(home, config) else cache?.removeDashboard(home, urlPath)
        } else if (config.homeAccess != null) {
            // Role-dependent generated dashboards (original-states) do not share the role-free sign-in slot.
            keep { removeDashboard(it, urlPath) }
        } else {
            config.sentText?.let { text -> keep { putDashboard(it, urlPath, text) } }
        }
    }

    /** HA failed to give [urlPath]'s config with [code]: unless the connection dropped, it isn't kept. */
    fun configFailed(urlPath: String?, code: String) {
        if (code != HaDashboardClient.DISCONNECTED && code != HaDashboardClient.SEND_FAILED) forgetDashboard(urlPath)
    }

    /** HA refused [urlPath] to this user, has no config for it or draws it from a strategy: it isn't kept. */
    fun forgetDashboard(urlPath: String?) {
        liveConfig(urlPath)
        val home = if (urlPath == HomeDashboardStrategy.PANEL) homeKey(currentAccount()) else null
        keep { removeDashboard(home ?: it, urlPath) }
    }

    // ---- The kept answers ----

    /** The cache's thread: the kept look goes on screen; the kept config waits for HA's access check ([take]). */
    private fun loaded(bundle: WarmDashboardCache.Bundle) {
        val usable = !bundle.isEmpty && current() && stillSignedIn()
        homeVersionKept = usable && bundle.homeWelcome?.has("core") == true
        if (usable) bundle.resources?.extraModules?.takeIf { it.isNotEmpty() }?.let { client()?.seedExtraModules(it) }
        post {
            if (usable && stillSignedIn()) applyLook(bundle)
            lookIn()
        }
        if (!usable) return
        val kept = bundle.config?.takeIf { WebFallback.dashboardReason(it) == null } ?: return
        if (liveConfigIn || !stillSignedIn()) return
        CompatWarmup.start(kept, viewPath())
        follow(firstPath, kept)
        config.set(firstPath to kept)
        // Access may have been known before the disk answered: then nothing else would take it.
        if (client()?.accessKnown() == true) take()
    }

    /** The last start's answers are on their way from the disk. */
    @Volatile private var reading = false

    /** What waits for them ([afterLook]). Main thread. */
    private val waiting = ArrayList<() -> Unit>()
    internal val held: Int get() = waiting.size

    /** Not through [post]: a client that's gone lets go of them too. Each block looks for itself whether it's still meant. */
    private val limit = Runnable { lookIn() }

    /**
     * Runs [block], which builds the view, once the kept look is on the page: a view built before it would be built again as it
     * lands. In order, and after [LOOK_WAIT_MS] without it. Main thread.
     */
    fun afterLook(block: () -> Unit) {
        if (!reading) return block()
        if (waiting.isEmpty()) view.mainHandler.postDelayed(limit, LOOK_WAIT_MS)
        waiting += block
    }

    private fun lookIn() {
        reading = false
        view.mainHandler.removeCallbacks(limit)
        val next = waiting.toList()
        waiting.clear()
        next.forEach { it() }
    }

    /** Main thread: the kept themes, theme choice and resources, unless the live ones came first. */
    private fun applyLook(bundle: WarmDashboardCache.Bundle) {
        if (!liveThemes) bundle.themes?.let { view.setThemes(it) }
        if (!liveUserTheme) bundle.userTheme?.let(view::setUserTheme)
        if (!liveResources && !view.resourcesKnown) bundle.resources?.let { view.resourcesList = it }
        bundle.homeWelcome?.let(view.header.welcome::kept)
        view.showThemeBackdrop()
    }

    /**
     * The kept config, once HA has said whether this user may open it: on screen only if they may, and only if the
     * dashboard is still one of their panels (an administrator may open any path, but one deleted or renamed since the
     * last start isn't drawn from disk before HA says it has no config).
     */
    private fun take() {
        val (path, kept) = config.getAndSet(null) ?: return
        val c = client() ?: return
        if (liveConfigIn || !current() || !stillSignedIn() || !c.mayOpen(path) || !c.isPanel(path)) return
        post { if (!liveConfigIn && stillSignedIn()) show(path, kept) }
    }

    /** Runs [block] on the cache's thread with the key this client's answers go under, if any. */
    private fun keep(block: WarmDashboardCache.(WarmDashboardCache.Key) -> Unit) {
        val k = key ?: return
        if (current() && stillSignedIn()) cache?.block(k)
    }

    private companion object {
        /** The disk answers within milliseconds. This only ends the wait for one that doesn't. */
        const val LOOK_WAIT_MS = 300L
    }
}

/**
 * Follow the first view off the UI thread before its cards request their states. Only the active view's entities
 * (plus [extra], e.g. sidebar items) are subscribed right away; when the dashboard has more views under
 * [MAX_DASHBOARD_ENTITIES], [onDeferred] arms the deferred second subscribe (released once the active view is usable
 * or after the hard limit). Only an unscoped client needs this head start.
 */
internal fun HaDashboardClient.followFirstView(
    config: DashboardConfig,
    path: String?,
    logTag: String,
    extra: Set<String> = emptySet(),
    onDeferred: (viewIndex: Int, all: Set<String>, first: Set<String>) -> Unit = { _, _, _ -> },
) {
    val index = config.viewIndex(path, currentUser.optString("id", "").ifEmpty { null })
    val view = config.views.getOrNull(index) ?: return
    if (CardRouter.followsAllEntities(view)) {
        if (followEntitiesIfUnscoped(null, emptySet())) Log.i(logTag, "Config in: following every entity")
        return
    }
    val refs = CardRouter.referencedEntities(view)
    val first = if (extra.isEmpty()) refs else refs + extra
    val all = CardRouter.dashboardEntities(config, MAX_DASHBOARD_ENTITIES)
    val rest = all?.count { it !in first } ?: 0
    if (followEntitiesIfUnscoped(first, first)) {
        Log.i(logTag, "Config in: following ${first.size} entities for the first view${if (rest > 0) " ($rest more after usable)" else ""}")
        if (rest > 0 && all != null) onDeferred(index, all, first)
    }
}
