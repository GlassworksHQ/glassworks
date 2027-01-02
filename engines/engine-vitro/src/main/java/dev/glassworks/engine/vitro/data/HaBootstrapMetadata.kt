/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.CONFIG_NOT_FOUND
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.DEFAULT_DASHBOARD_PANEL
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.ViewConfig
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * What Home Assistant tells [HaDashboardClient] once per connection and again when it changes: its version and config,
 * the signed-in user and their panels (who may open which dashboard, [mayOpen]), the dashboard list and the requested
 * dashboard's config, the Lovelace resources, themes, the user's language and formats with HA's strings, and the
 * registries native cards draw with ([HaDisplay]) and web islands read ([watchRegistries]). It asks for them over the
 * client's [HaWsTransport] when a connection authenticates, in the order HA's frontend does; the client is the facade,
 * which owns this, the transport, the entity states ([HaEntitySync]) and the close.
 *
 * ## Locks
 *
 * - [pathLock] guards the requested dashboard's path state. Held while the requested path is read and its
 *   `lovelace/config` sent: taken before the transport's queue lock, never inside it or another lock of the client's.
 * - [accessLock] guards who the user is and which panels they have, and the answers waiting for them: a leaf. Nothing
 *   is taken inside it, and the held answers run after it is released.
 * - [registryLock] guards the registry feed. Held while a registry read's generation is checked, counted in
 *   [displayCount] and sent (with `expectedGen`): taken before the transport's queue lock, never inside it. The end
 *   of a connection takes it on its own on the reader thread, after the generation is bumped and the queue lock
 *   released: the client's `generationEnded` (the entity subscriptions dropped, [HaEntitySync.connectionLost], which
 *   takes nothing) and [connectionEnded] (the display counters reset).
 * - [storeWriteLock] is the client's close fence: held while [HaDisplay] and [HaLocale] are written, so no write lands
 *   after close() returns. Nothing is sent under it here. (Under it, an entity snapshot of [HaEntitySync] calls
 *   [loadDisplayFor], which sends through [DisplayRequests]: atomics, and its own `lock`, a leaf.)
 * - [DisplayRequests]' `lock` (a plain monitor) guards the connect request's state and the domains left waiting for
 *   it: a leaf. Only lock-free reads of [HaDisplay] happen inside it, and nothing is sent under it.
 *
 * None of these four is ever taken inside another, so with the client's and the transport's the order is:
 *
 * ```
 * pathLock       → queueLock
 * registryLock   → queueLock
 * entitySubLock  → queueLock, EntityStore              (HaEntitySync)
 * storeWriteLock → queueLock, EntityStore, HaDisplay, HaLocale
 * a held subscription's monitor → queueLock            (HeldSubscriptions)
 * sharedSubscriptions → queueLock                     (SharedSubscriptions)
 * accessLock, sendLock, backoffLock, timerLock, burstLock ([RegistryBursts]), DisplayRequests' lock: leaves
 * end of a connection (reader thread): queueLock, released → registryLock (entity subscriptions dropped)
 *                                      → [requests fail, no lock] → registryLock (display counters reset)
 * ```
 *
 * The ranks of their [OrderedLock]s say the same: the client's seven [OrderedLock.CLIENT] (none inside another, `accessLock`
 * a leaf), `queueLock` [OrderedLock.QUEUE] (a leaf), and the rest [OrderedLock.LEAF] leaves, [EntityStore]'s, [HaDisplay]'s
 * and [HaLocale]'s included, and [DisplayCount]'s `displayLock`. The client's tests check it as they run ([LockOrder]).
 *
 * What [HaWsTransport]'s KDoc promises still holds: a registry refetch checks the generation and sends while it holds
 * [registryLock], and [connectionEnded] takes it after the bump, so no refetch can leave [displayCount] raised for
 * the next connection.
 */
internal class HaBootstrapMetadata(
    private val haBase: String,
    private val store: EntityStore,
    private val transport: HaWsTransport,
    private val listener: HaDashboardClient.Listener,
    /** The client's: true once it is closed. */
    private val closed: AtomicBoolean,
    /** The client's close fence ([HaDashboardClient]'s `storeWriteLock`). */
    private val storeWriteLock: OrderedLock,
    /**
     * How many display reads are still out on this connection ([DisplayCount], the client's `displayPending`): counted
     * and settled here alone, each for the connection it was sent on.
     */
    private val displayCount: DisplayCount,
    /** The waits between `lovelace/config` retries ([HaDashboardClient]'s `configRetryMs`). */
    private val configRetryMs: LongArray,
    /** A GET's answer (null when unreadable), off the socket's threads: [BubbleModules]' legacy file. */
    private val fileProbe: (url: String) -> BubbleModules.FileProbe?,
    /** Who asks [HaFrontend] for strings: the client, whose strings they are. */
    private val requester: Any,
    /** The entities whose display data is loaded ([HaEntitySync.displayIds]). */
    private val displayIds: () -> Collection<String>,
    private val core: HaCoreConfig,
    private val deferral: StartupDeferral = StartupDeferral(false),
    private val shared: SharedSubscriptions,
) {
    @Volatile private var requestedDashboardPath: String? = null
    val haConfig get() = core.current

    /** The version HA's `auth_ok` reported, which the themes carry (HA's base theme follows its frontend release). */
    val haVersion: String get() = release?.version.orEmpty()

    private data class Release(val generation: Int, val version: String)
    @Volatile private var release: Release? = null

    fun authenticated(authOk: JSONObject) {
        val version = authOk.optString("ha_version", "")
        release = Release(transport.generation, version)
        core.signedIn(version)
    }

    // This connection's confirmed auth/current_user answer (null while disconnected or pending).
    @Volatile private var account: HomeAccess? = null
    // Kept across short disconnects of the same sign-in so visible headers and views do not flicker; cleared on close().
    @Volatile private var lastAccount: HomeAccess? = null
    val currentUser: JSONObject get() = (account ?: lastAccount)?.user ?: JSONObject()
    val knownUserId: String? get() = account?.userId
    fun adminOn(generation: Int) = account?.let { it.admin && it.userId != null && it.matches(currentUser, generation) } == true

    /**
     * `lovelace/dashboards/list` as Home Assistant last answered it on this connection, for the panel's Dashboard select
     * ([HaDashboardClient.Listener.onDashboards]); null until it has, or when it refused. Who may open which is
     * [mayOpen]'s.
     */
    @Volatile var dashboards: List<DashboardSummary>? = null
        private set

    /** This connection's `get_panels`, null until answered or if refused. */
    @Volatile var panels: HaPanels? = null
        private set

    /**
     * True once the latest `get_panels` has answered, with the panels or with an error. False again while HA's panels
     * changed (`panels_updated`) and the new answer is on its way: nothing is handed on with the old one.
     */
    @Volatile private var panelsAnswered = false

    /** Bumped for every `get_panels` asked: only the latest answer counts. */
    private val panelsGeneration = AtomicInteger(0)

    /**
     * The dashboard whose config was last handed on ([hasDelivered]): checked again when HA's panels change. The path
     * state (this, [requestedDashboardPath], [dashboardActive], [missedRefetch]) is written under [pathLock], and every
     * check whose result decides a write sits in the same section as that write; listeners are called after it.
     */
    @Volatile private var deliveredDashboard: String? = null
    @Volatile private var hasDelivered = false
    /** Unlike this connection's delivery, a drawn named dashboard survives a reconnect. Under pathLock. */
    private var drawnDashboard: String? = null

    /** Guards [heldForAccess]; never held while a held answer runs. */
    private val accessLock = OrderedLock(OrderedLock.CLIENT, "accessLock", leaf = true)

    /** Answers that wait for HA to say who the user is and which panels they have ([afterAccessKnown]). */
    private val heldForAccess = ArrayList<() -> Unit>()

    private fun accessKnown(): Boolean = account != null && panelsAnswered

    /** Whether Home Assistant has said, on this connection, who the user is and which panels they have. Any thread. */
    fun accessKnownNow(): Boolean = accessLock.locked { accessKnown() }

    /**
     * Runs [block] once Home Assistant has said who the user is and which panels they have, now if it has: a dashboard
     * config isn't handed on before Vitro knows whether HA's frontend would show it to this user, and every card is
     * built knowing whether the user is an administrator (HA's error cards show them more).
     */
    private fun afterAccessKnown(block: () -> Unit) {
        accessLock.locked {
            if (!accessKnown()) {
                heldForAccess += block
                return
            }
        }
        block()
    }

    /** Runs what [afterAccessKnown] held, once both answers are in. */
    private fun releaseHeldForAccess() {
        val ready = accessLock.locked {
            if (!accessKnown()) return
            ArrayList(heldForAccess).also { heldForAccess.clear() }
        }
        defaultPanel.check() // before the answers held for a panel that isn't the default any more
        ready.forEach { HaWsTransport.contained("held answer") { it() } } // a throw skips no other, nor onAccessKnown
        if (!closed.get()) listener.onAccessKnown() // after the held answers: a config held for this reaches the listener first
    }

    fun mayOpen(urlPath: String?) = panels.mayOpenDashboard(urlPath, account?.admin == true)

    /**
     * Whether [urlPath]'s dashboard (`lovelace` for none) is a Lovelace dashboard ([panels]) HA listed for this user on this
     * connection (for an admin, any that exists): false until HA answered, when it refused, and for another panel (`light`).
     * What a kept config ([WarmDashboardCache]) needs besides [mayOpen], true for an admin anywhere.
     */
    fun isPanel(urlPath: String?): Boolean = panels?.components?.get(urlPath?.takeIf { it.isNotEmpty() } ?: DEFAULT_DASHBOARD_PANEL) == "lovelace"

    /**
     * Asks HA for this user's panels (`get_panels`, as HA's frontend does on connect and on every `panels_updated`).
     * Until the answer, configs wait ([afterAccessKnown]); then the dashboard already handed on is checked again.
     */
    private fun fetchPanels() {
        val generation = accessLock.locked {
            panelsAnswered = false
            panelsGeneration.incrementAndGet()
        }
        transport.request(JSONObject().put("type", "get_panels")) { res ->
            // A dropped connection asks again on the reconnect.
            if (isTransportError(res)) return@request
            val got = HaPanels.parse(res)
            val previous = panels
            accessLock.locked {
                if (generation != panelsGeneration.get()) return@request
                panels = got
                panelsAnswered = true
            }
            releaseHeldForAccess()
            recheckDelivered(previous)
            generated.configChanged() // the Home overview follows `hass.panels`
        }
    }

    /**
     * The dashboard on screen, checked again against the user's panels as they are now: one HA's frontend no longer
     * routes to for this user (it became admin only, or was removed) is refused
     * ([HaDashboardClient.Listener.onDashboardRefused]).
     */
    private fun recheckDelivered(previous: HaPanels? = null) = afterAccessKnown {
        // Read, check and clear as one, under [pathLock] like every write of the claim: a [claimDashboard] on the main
        // thread can't land between them and have its claim cleared. The listener is called after, outside the lock.
        val refused = pathLock.locked {
            if (closed.get()) return@afterAccessKnown
            val path = deliveredDashboard
            val disappeared = path != null && previous?.components?.get(path) == "lovelace" &&
                panels?.components?.containsKey(path) == false && HaPanels.namedDashboard(path)
            // Only an admin needs the second check on Back. A revoked user is refused on claim alone.
            if (disappeared && !dashboardActive && mayOpen(path)) missedRefetch = true
            if (!dashboardActive || !hasDelivered || path != requestedDashboardPath) return@afterAccessKnown
            if (mayOpen(path)) {
                // An admin can still read a dashboard while an integration reloads. Check the config too:
                // deleting a dashboard can fire panels_updated alone.
                if (disappeared) fetchDashboard(path)
                return@afterAccessKnown
            }
            if (waitForStart(path, dashboardFetch)) return@afterAccessKnown
            hasDelivered = false
            path
        }
        listener.onDashboardRefused(refused)
    }

    private val themes = ThemeFeed(transport, shared, listener) { haVersion }
    private val defaultPanel = DefaultPanel(transport, shared, listener, { haConfig }) { if (accessKnownNow()) DefaultPanel.Known(panels) else null }

    fun fetchResources() = resources.fetchResources()

    fun seedExtraModules(urls: List<String>) = resources.seedExtraModules(urls)

    /** `lovelace/dashboards/list`, for the panel's Dashboard select: the user's dashboards, once their panels are known. */
    private fun fetchDashboardList() {
        transport.request(JSONObject().put("type", "lovelace/dashboards/list")) { res ->
            if (!res.optBoolean("success", false)) return@request
            val out = HaPanels.dashboards(res.optJSONArray("result") ?: JSONArray())
            dashboards = out
            // Filtered as it's handed on, under the panels known then: the user's list, as HA's frontend has it.
            afterAccessKnown { listener.onDashboards(out.filter { mayOpen(it.urlPath) }) }
        }
    }

    /**
     * False while the page shows a fallback (non-dashboard) page: no dashboard is fetched on a reconnect or a
     * `lovelace_updated`, and an answer still on its way is dropped.
     */
    @Volatile private var dashboardActive = true

    /**
     * Held while the requested path is read and a request for it is sent, or the path is changed: a refetch that read
     * path A can't land after a navigation to B and make A the requested one again. Taken before the transport's
     * queue lock, never inside it (no result callback runs under it).
     */
    private val pathLock = OrderedLock(OrderedLock.CLIENT, "pathLock")

    /** A cached dashboard is on screen again. Check its access anew in [recheckDelivered]. */
    fun claimDashboard(urlPath: String?) {
        val rerun = pathLock.locked {
            requestedDashboardPath = urlPath; dashboardActive = true; deliveredDashboard = urlPath; hasDelivered = true
            drawnDashboard = urlPath
            val r = if (missedRefetch) GeneratedDashboards.Reclaim.Refetch else generated.reclaim(urlPath)
            if (r === GeneratedDashboards.Reclaim.Refetch) fetchDashboard(urlPath)
            (r as? GeneratedDashboards.Reclaim.Rerun)?.run
        }
        // Run outside pathLock (disconnected settlement nests entitySubLock under pathLock) and only while authenticated.
        if (rerun != null && transport.isAuthenticated) rerun()
        recheckDelivered()
    }

    /**
     * A refetch was skipped while the page showed the fallback; the next claim fetches instead of reusing. Cleared
     * only by [dashboardShown], where the page puts a config on screen: an answer dropped on the way leaves it set.
     */
    @Volatile private var missedRefetch = false

    /** The page put the config it got on screen: nothing skipped is owed any more. */
    fun dashboardShown() = pathLock.locked {
        drawnDashboard = requestedDashboardPath
        missedRefetch = false
    }

    /** The page left the dashboards for the fallback; the next [fetchDashboard] or [claimDashboard] takes them back. */
    fun releaseDashboard() {
        val fetch = pathLock.locked {
            dashboardActive = false
            drawnDashboard = null
            hasDelivered = false
            dashboardFetch
        }
        // A generated dashboard isn't regenerated while the fallback shows: coming back fetches and generates it again.
        if (generated.stop(fetch)) pathLock.locked { missedRefetch = true }
    }

    /** The dashboards HA's frontend makes up itself (no config, `original-states`, the Home panel), made here instead. */
    private val generated = GeneratedDashboards(
        transport, shared, ::watchRegistries, PanelRequests(transport, ::panelLists), core,
        { account }, { panels?.components }, { panelsAnswered }, EnergyWords(transport) { words.ensure(revalidate = true, settled = it) },
        { home, version -> listener.onHomeSettings(home, version) }, { listener.homeVersionWanted() },
        { listener.onEnergyPrefs(it) }, { if (bursts.hasPending(transport.generation)) -1L else strategyShelf.registryRevision },
        { panel, source, token -> strategyShelf.noteConfirmed(panel, source, token) },
    )
    fun seedStrategySettings(token: StrategyToken?) = generated.seedSettings(token)

    /** A socket can already accept commands before its `auth_ok` reaches this client. A null list targets the area. */
    fun allowsRoomLights(generation: Int, ids: JSONArray?): Boolean {
        val confirmed = release ?: return false
        if (confirmed.generation != generation) return false
        return !HaRelease.has(HaChange.ROOM_LIGHT_TARGETS, confirmed.version) ||
            (ids != null && generated.allowsRoomLights(ids))
    }

    /** Whether [urlPath] is still the dashboard the page shows: a generated config for another one goes nowhere. */
    private fun stillShown(urlPath: String?) = !closed.get() && dashboardActive && requestedDashboardPath == urlPath

    /**
     * [urlPath] has no saved config: HA's frontend shows its default view, except for the default dashboard when HA
     * has no `lovelace` dashboard (`ha-panel-lovelace.ts` `_fetchConfig`): that goes to the Home panel (#1855). A
     * path that isn't a Lovelace dashboard ([isPanel]) goes to the page to route, never to the generated view.
     */
    private fun noConfig(urlPath: String?, fetch: Int) {
        val path = urlPath?.ifEmpty { null } ?: DEFAULT_DASHBOARD_PANEL
        if (path != DEFAULT_DASHBOARD_PANEL) {
            return if (isPanel(path)) defaultConfig.deliver(pathLock, urlPath, fetch, { stillShown(urlPath) && dashboardFetch == fetch }, listener)
            else listener.onDashboardConfigFailed(urlPath, CONFIG_NOT_FOUND)
        }
        transport.request(JSONObject().put("type", "lovelace/dashboards/list")) { res ->
            // The connection, not HA, failed: the reconnect fetches the dashboard again. A newer fetch has its own answer.
            if (isTransportError(res) || !stillShown(urlPath) || pathLock.locked { dashboardFetch != fetch }) return@request
            // A list HA refused is no proof there's no `lovelace` dashboard: its error, tried again on the next connection.
            val list = res.takeIf { it.optBoolean("success", false) }?.optJSONArray("result") ?: return@request listener
                .onDashboardConfigFailed(urlPath, res.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" })
            val has = (0 until list.length()).any { list.optJSONObject(it)?.optString("url_path") == DEFAULT_DASHBOARD_PANEL }
            if (has) defaultConfig.deliver(pathLock, urlPath, fetch, { stillShown(urlPath) && dashboardFetch == fetch }, listener) else listener.onSentToHomePanel(urlPath)
        }
    }

    /** Fetches the requested dashboard again (reconnect, `lovelace_updated`), unless the page has left the dashboards. */
    private fun refetchDashboard() = pathLock.locked {
        if (dashboardActive) fetchDashboard(requestedDashboardPath) else missedRefetch = true
    }

    /** Bumped by every [fetchDashboard]: the retries of an older one stop. Under [pathLock]. */
    private var dashboardFetch = 0
    private val defaultConfig = DefaultConfigMark()
    private var retryOnStart: Int? = null

    /** Recheck a missing panel, including on return from HA's recovery page with a list from early startup. */
    fun loadDashboard(path: String?) {
        val recheck = pathLock.locked {
            if (path == null || !HaPanels.namedDashboard(path) || panels?.components?.containsKey(path) != false) return@locked false
            val drawn = stillShown(path) && deliveredDashboard == path
            if (drawn) hasDelivered = true // A drawn dashboard can lose access even if the config never answers.
            drawn || !dashboardActive
        }
        if (recheck) fetchPanels()
        fetchDashboard(path)
    }

    /** A restarting HA can answer before its YAML dashboards are registered. Under pathLock. */
    private fun waitForStart(path: String?, fetch: Int): Boolean {
        if (!HaPanels.namedDashboard(path) || !core.dashboardsPending(drawnDashboard == path)) return false
        retryOnStart = fetch
        return true
    }

    /** Loads a different Lovelace dashboard config over the live socket; its answer alone may start or stop a generation. */
    fun fetchDashboard(urlPath: String?) = pathLock.locked {
        requestedDashboardPath = urlPath
        dashboardActive = true
        requestDashboard(urlPath, (++dashboardFetch).also(generated::own), attempt = 0)
    }

    /** Asks for [urlPath]'s config, for fetch [fetch] (its [attempt]th retry). Under [pathLock]. */
    private fun requestDashboard(urlPath: String?, fetch: Int, attempt: Int) {
        val msg = JSONObject().put("type", "lovelace/config")
        if (!urlPath.isNullOrEmpty()) msg.put("url_path", urlPath)
        val answer = answer@{ res: JSONObject ->
            // The connection, not Home Assistant, failed: the reconnect asks again (onAuthenticated). Reporting it
            // would send a dashboard that exists to the fallback as "not found".
            if (isTransportError(res)) return@answer
            // An error that may pass (HA still starting answers `unknown_command` until Lovelace is loaded; a passing
            // `home_assistant_error`) is asked again, a few times with more time between: HA's frontend reads the
            // config again too, when its connection is back. Only `config_not_found` means HA has none, and a config
            // over the socket's limit ([HaOversize]) won't be under it a few seconds later.
            val code = res.optJSONObject("error")?.optString("code", "").orEmpty()
            val ok = res.optBoolean("success", false)
            // Record the failed read now. HA can finish starting before the user's panels arrive.
            if (!ok && pathLock.locked { stillShown(urlPath) && dashboardFetch == fetch && waitForStart(urlPath, fetch) }) return@answer
            val temporary = !ok && code != CONFIG_NOT_FOUND && code != HaOversize.CODE
            if (temporary && attempt < configRetryMs.size) {
                val due = transport.schedule(configRetryMs[attempt]) {
                    pathLock.locked {
                        // Only while it is still the fetch the page waits for: a newer one (a reconnect, another
                        // dashboard, lovelace_updated) or a page gone to the fallback ends the retries.
                        if (closed.get() || !dashboardActive || dashboardFetch != fetch || urlPath != requestedDashboardPath) return@locked
                        requestDashboard(urlPath, fetch, attempt + 1)
                    }
                }
                if (due) return@answer
            }
            // lovelace_updated can beat panels_updated. Don't replace an open dashboard with an empty
            // generated view on the strength of a panel list from before the edit.
            if (code == CONFIG_NOT_FOUND && isPanel(urlPath) && panelsAnswered &&
                HaPanels.namedDashboard(urlPath) && stillShown(urlPath)) fetchPanels()
            // Nothing is handed on before HA has said whether this user may see the dashboard.
            afterAccessKnown {
                // Whether the answer is still the page's, whether the user may open it, and the claim it makes are one
                // decision under [pathLock]: a [claimDashboard] or [fetchDashboard] for another path on the main thread
                // can't land between them and have its claim overwritten by this stale answer. Listeners run after.
                val allowed = pathLock.locked {
                    if (!stillShown(urlPath)) return@afterAccessKnown
                    // A newer fetch of the same dashboard supersedes an error or retry held for access.
                    if ((attempt > 0 || !ok) && dashboardFetch != fetch) return@afterAccessKnown
                    val allowed = mayOpen(urlPath)
                    if ((!allowed || !ok) && waitForStart(urlPath, fetch)) return@afterAccessKnown
                    // Keep a dashboard through a failed refresh. A config HA did give but Vitro can't draw
                    // (including a strategy's failed generation) still goes to HA's page.
                    if (allowed && temporary && hasDelivered && deliveredDashboard == urlPath && HaPanels.namedDashboard(urlPath)) return@afterAccessKnown
                    hasDelivered = allowed && (ok || code == CONFIG_NOT_FOUND && isPanel(urlPath))
                    deliveredDashboard = urlPath
                    allowed
                }
                val cfgObj = res.optJSONObject("result") ?: JSONObject()
                fun deliver() = when {
                    !allowed -> listener.onDashboardRefused(urlPath)
                    ok && generated.generates(cfgObj, urlPath) -> generated.start(fetch, urlPath, cfgObj, haVersion, { stillShown(urlPath) },
                        { listener.onDashboardConfig(urlPath, it) }, { listener.onDashboardConfigFailed(urlPath, it) })
                    ok -> DashboardConfigRead.deliver(listener, urlPath, cfgObj)
                    code == CONFIG_NOT_FOUND -> noConfig(urlPath, fetch)
                    else -> listener.onDashboardConfigFailed(urlPath, code)
                }
                if (allowed && ok && generated.generates(cfgObj, urlPath)) {
                    handoffRegistries(::deliver)
                } else {
                    generated.stop(fetch)
                    deliver()
                }
            }
        }
        DashboardConfigRead.requestConfig(transport, urlPath, msg, answer)
    }

    // ---- Registries for native cards and web islands ----

    /**
     * Guards the registry feed's state below. Taken before the transport's queue lock (start and stop send), never
     * inside it; the transport never takes it. The end of a connection takes it on its own, after the generation is
     * bumped ([connectionEnded], and the client's `generationEnded`).
     */
    val registryLock = OrderedLock(OrderedLock.CLIENT, "registryLock")
    private val registryWatchers = ArrayList<(JSONObject) -> Unit>()

    /** The connection ([HaWsTransport.generation]) the feed runs on, -1 when it doesn't run. */
    private var registryGen = -1

    /**
     * Bumped by every [startRegistries]: a read the feed sent before it stopped and started again on the same
     * connection (where [registryGen] is the same again) puts nothing into the new feed's [registryParts].
     */
    private var registryEpoch = 0
    private var registrySubs: List<Int> = emptyList()

    /** Each registry's last `result` on this connection; the set goes out once all four answered. */
    private val registryParts = HashMap<HassRegistries.Kind, Any?>()
    private var registriesNow: JSONObject? = null
    private val confirmed = LongArray(HassRegistries.Kind.values().size) { -1L }
    private var handoffs = 0

    /** Keep the feed alive while start releases the old watcher and installs its replacement. Never call it under the lock. */
    private fun handoffRegistries(start: () -> Unit) {
        registryLock.locked { handoffs++ }
        try {
            start()
        } finally {
            registryLock.locked {
                handoffs--
                stopIfUnused()
            }
        }
    }

    private fun stopIfUnused() {
        if (registryWatchers.isEmpty() && handoffs == 0 && registryGen >= 0) stopRegistries()
    }

    /** A failed refresh leaves the previous lists available to islands. A panel needs a confirmed pair in HA's order. */
    private fun panelLists(reg: JSONObject): PanelRequests.Lists? = registryLock.locked {
        if (registryGen != transport.generation || !transport.isAuthenticated || registriesNow !== reg ||
            !bursts.settled(registryGen, confirmed)
        ) return@locked null
        val areas = registryParts[HassRegistries.Kind.AREAS] as? JSONArray ?: return@locked null
        val floors = registryParts[HassRegistries.Kind.FLOORS] as? JSONArray ?: return@locked null
        PanelRequests.Lists(areas, floors)
    }

    /**
     * HA's registries as its frontend hands them to cards ([HassRegistries]: `{entities, devices, areas, floors}`), for
     * web islands. Nothing is fetched or subscribed until the first watcher: then the four lists are read and each is
     * read again on its `*_registry_updated` event (debounced, as HA's frontend does), on every connection, until the
     * last handle is called. [onChange] gets the whole set on the socket's thread, now when one is known and on every
     * change; the returned handle stops it.
     */
    fun watchRegistries(onChange: (JSONObject) -> Unit): () -> Unit {
        val now = registryLock.locked {
            registryWatchers += onChange
            startRegistries()
            registriesNow
        }
        now?.let(onChange)
        return {
            registryLock.locked {
                if (registryWatchers.remove(onChange)) stopIfUnused()
            }
        }
    }

    /** Starts the feed on this connection when someone watches and it doesn't run yet. Under [registryLock]. */
    private fun startRegistries() {
        val gen = transport.generation
        if (registryWatchers.isEmpty() || !transport.isAuthenticated || registryGen == gen) return
        registryGen = gen
        val epoch = ++registryEpoch
        confirmed.fill(-1L)
        registryParts.clear(); registriesNow = null
        // The registries native cards draw with have their events on every connection, and
        // a refetch of one feeds the islands too. Only the floors' are the islands' alone.
        registrySubs = HassRegistries.Kind.values().filter { it !in DisplayRegistryFollows.KINDS }.map { kind ->
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", kind.event), expectedGen = gen) {
                bursts.refetch(kind, gen)
            }
        }.filter { it > 0 }
        for (kind in HassRegistries.Kind.values()) registryReads.fetch(kind, gen, epoch, display = false, initial = true)
    }

    /** Stops the feed and forgets the registries: nobody watches. Under [registryLock]. */
    private fun stopRegistries() {
        if (registryGen == transport.generation) registrySubs.forEach(transport::unsubscribe)
        registrySubs = emptyList()
        registryGen = -1
        registryReads.stopFeed(registryEpoch)
        registryParts.clear()
        registriesNow = null
    }

    /** Passive invalidation guard for a shelved generated panel. */
    val strategyShelf: StrategyShelfGuard = StrategyShelfGuard(transport, shared, store) { follows.floorsOn(it) }

    /** Each registry's refetch, once its burst of update events is over ([RegistryBursts]). */
    private val bursts = RegistryBursts(transport, ::readRegistryAgain) { strategyShelf.onRegistryEvent() }

    private val registryReads = RegistryReads(
        transport, registryLock, bursts, displayCount, ::settleDisplay, ::applyRegistryDisplay, ::deliverRegistry,
        onRefetchReply = { strategyShelf.onRegistryEvent() },
    )

    /** Follows what native cards' names are made of: devices, areas and floors. */
    private val follows = DisplayRegistryFollows(transport, registryLock, bursts, registryReads)

    private fun applyRegistryDisplay(kind: HassRegistries.Kind, gen: Int, res: JSONObject) {
        if (res.optBoolean("success", false) && !res.isNull("result")) applyDisplay {
            when (kind) {
                HassRegistries.Kind.ENTITIES -> res.optJSONObject("result")?.let(HaDisplay::applyRegistry)
                HassRegistries.Kind.DEVICES -> res.optJSONArray("result")?.let { HaDisplay.applyDevices(it); listener.onDevices(it) }
                HassRegistries.Kind.AREAS -> res.optJSONArray("result")?.let(HaDisplay::applyAreas)
                HassRegistries.Kind.FLOORS -> res.optJSONArray("result")?.let(HaDisplay::applyFloors)
            }
        }
        // An area put on a floor: its name needs the floors, read now if they aren't followed yet.
        if (kind == HassRegistries.Kind.AREAS) follows.floorsIfNeeded(gen)
        // A new entity may be of an integration whose icons and state words aren't in yet, or named after its device.
        if (kind == HassRegistries.Kind.ENTITIES) {
            val ids = displayIds()
            deferral.noteEntityRegistry(ids) { displayBatch { requests.flushDeferredIcons() } }
            requests.registryLoaded(gen)
            loadDisplayFor(ids)
        }
    }

    private fun deliverRegistry(kind: HassRegistries.Kind, gen: Int, epoch: Int, revision: Long, res: JSONObject) {
        val (set, watchers) = registryLock.locked {
            if (gen != transport.generation || registryGen != gen || registryEpoch != epoch) return
            // A refused list (an older Home Assistant without floors) counts as empty; a failed refetch keeps the
            // last answer.
            val success = res.optBoolean("success", false)
            confirmed[kind.ordinal] = if (success) revision else -1L
            if (success) registryParts[kind] = res.opt("result")
            else if (kind !in registryParts) registryParts[kind] = null
            if (registryParts.size < HassRegistries.Kind.values().size) return
            val built = HassRegistries.build(registryParts)
            registriesNow = built
            built to registryWatchers.toList()
        }
        watchers.forEach { it(set) }
    }

    /** [kind]'s burst on connection [gen] is over: read it once, for whoever still wants it there. */
    private fun readRegistryAgain(kind: HassRegistries.Kind, gen: Int) {
        // For the connection still up: native cards' registries always, the islands' feed only while it still runs
        // (the last watcher may have gone meanwhile). Checked and sent under one lock, which stopRegistries() takes
        // too: a stop can't slip in between.
        registryLock.locked {
            if (gen != transport.generation) return
            val epoch = if (registryGen == gen) registryEpoch else -1
            val display = kind in DisplayRegistryFollows.KINDS || (kind == HassRegistries.Kind.FLOORS && follows.floorsOn(gen))
            if (epoch >= 0 || display) registryReads.fetch(kind, gen, epoch, display)
        }
    }

    /**
     * The end of a connection (on the reader thread, after its requests failed with `disconnected`, no transport lock
     * held, before the next connection can authenticate): what this client counted for it goes. The generation is
     * already bumped, so the display requests of the old connection settle no more, and the next connection asks for
     * its display data afresh. Under [registryLock], which a registry refetch holds from its generation check through
     * its count and send: a refetch that saw the old generation is done before the reset, and one after sees the new
     * one, so none can raise [displayCount] after it. The client calls it only for the generation that just ended.
     */
    fun connectionEnded() {
        clearConnectionAccess()
        deferral.connectionEnded()
        registryLock.locked { registryReads.connectionEnded(); displayCount.reset(); displayChanged.set(false); registriesNow = null }
        generated.connectionEnded()
        strategyShelf.connectionEnded()
    }

    /** Some display data arrived since the last re-render; without it (all refused) there is nothing to redraw. */
    private val displayChanged = AtomicBoolean(false)

    /**
     * Writes display data ([HaDisplay] is shared by every client) only while this client is open, under the lock
     * close() takes: a client retired mid-callback can't put its server's names into the next one's.
     */
    private fun applyDisplay(write: () -> Unit) = storeWriteLock.locked {
        if (closed.get()) return
        write()
        displayChanged.set(true)
    }

    /**
     * One display request answered. Re-render once all of them are in, and only when some display data arrived: a
     * notification for nothing would look like a state change to every listener.
     */
    private fun settleDisplay(gen: Int) {
        if (displayCount.settle(gen) && displayChanged.getAndSet(false) && !closed.get()) { store.renotifyAll(); generated.configChanged() }
    }

    /**
     * Sends a batch of display requests ([send]) holding one count of its own: an answer that lands (on the socket's
     * thread) before the batch's last request is counted can't bring [displayCount] to zero, so the cards re-render
     * once when the whole batch is in, not once early and again after. [send] gets the batch's connection, which its
     * requests are counted for: never a later one, even if this one ends meanwhile. One already ended sends nothing.
     */
    private inline fun displayBatch(gen: Int = transport.generation, send: (gen: Int) -> Unit) {
        if (!displayCount.count(gen)) return
        try {
            send(gen)
        } finally {
            settleDisplay(gen)
        }
    }

    /**
     * Asks HA for the icon and state translations the [entityIds] need (their domains, and the integrations of the
     * ones with a translation key), the way HA's frontend loads them, and re-renders once they've all arrived. Also
     * for an entity subscription's first snapshot ([HaEntitySync]), under the client's [storeWriteLock].
     */
    fun loadDisplayFor(entityIds: Collection<String>): Unit = displayBatch { gen ->
        deferral.loadIcons(entityIds, { wait -> requests.load(gen, entityIds, deferIcons = wait) }, requests::flushDeferredIcons)
    }

    /** [view] is the one on screen: what it can't be drawn right without is asked for now ([StartupDeferral]). */
    fun noteVisibleView(view: ViewConfig) = deferral.noteVisibleView(view) { displayBatch { requests.flushDeferredIcons() } }

    /** The page is there: what waited for that goes out. */
    fun onFirstPaint() = deferral.onFirstPaint { displayBatch { requests.flushDeferredIcons() } }

    /** Connection generation and `components` array from its initial `get_config`. */
    @Volatile private var initialComponents: Pair<Int, JSONArray>? = null

    /** The display requests ([DisplayRequests]): every component's words at connect, the rest per domain. */
    private val requests = DisplayRequests(
        transport,
        displayCount,
        { write -> applyDisplay(write) },
        ::settleDisplay,
        { gen ->
            // Not for the last answer out: its settle tells every listener, the waiting sheets' too, once (#1808 review).
            if (!closed.get() && !displayCount.isLast(gen)) store.renotifyWordsIn()
        },
        loadedComponents = { gen -> initialComponents?.takeIf { it.first == gen }?.second },
        onComponentsSettled = { if (!closed.get() && transport.isAuthenticated) words.ensure(revalidate = true) },
        onComponentLoaded = core::componentLoaded,
    )

    /**
     * Applies a locale update and, when the language changed, asks again for every translation in the new one (the
     * frontend's `_refetchCachedHassTranslations`); the listener draws the view again either way.
     */
    private fun applyLocale(update: () -> Any?) {
        // Under the lock close() takes: an update that passed the check finishes before close() returns, so a
        // retired client can't write its user's locale over the next client's.
        val languageChanged = storeWriteLock.locked {
            if (closed.get()) return
            val before = HaLocale.current
            val zone = HaLocale.timeZone().id
            update()
            // Only what changes a text: HA's own zone arriving while the user keeps the panel's changes nothing.
            if (HaLocale.current == before && HaLocale.timeZone().id == zone) return
            HaLocale.current.language != before.language
        }
        if (languageChanged) languageChanged()
        localeChanged()
    }

    /** The user's language or HA's strings changed: the view draws again, and the generated panels are made again. */
    private fun localeChanged() {
        listener.onLocaleChanged()
        generated.configChanged()
        defaultConfig.refetchIfChanged(pathLock, { dashboardFetch to requestedDashboardPath }, ::refetchDashboard)
    }

    /** The words of a language the user just picked: HA's backend translations again, and its frontend strings. */
    private fun languageChanged() {
        languageChangeSeamForTests?.invoke()
        // The clear and the connection it's for, read as one step: what's forgotten is asked for again on that
        // connection, or by its startup when it hasn't run yet (a change on HaFrontend's thread just after `auth_ok`,
        // or between connections): not before it, whose reset would lose their count (#1824, #1826, #1834 review).
        val gen = storeWriteLock.locked {
            if (closed.get()) return
            requests.languageChanged {
                HaDisplay.forgetTranslations()
                displayCount.requested.removeAll { it.startsWith("d:") || it.startsWith("p:") || it.startsWith("pw:") }
            }
        }
        if (gen != null) {
            requests.loadComponentWords(gen)
            // On that connection only: a later one's startup asks for them itself.
            displayBatch(gen) { requests.load(it, displayIds()) }
        }
        words.ensure()
    }

    /** HA's own origin, where its frontend files are (`http(s)://host:port`). */
    private val origin: String? = runCatching { java.net.URL(haBase).let { "${it.protocol}://${it.authority}" } }.getOrNull()

    /** Lovelace resources merged with HA start-page extra modules and Bubble Card module probes. */
    private val resources: HaResources = HaResources(haBase, origin, transport, listener, closed, fileProbe) {
        words.ensure(revalidate = true)
    }

    /** HA's strings in the user's language ([FrontendWords]), then the view draws again; a language HA matched anew too. */
    private val words: FrontendWords = FrontendWords(
        transport, requester, origin, closed, deferral, { haVersion }, resources::currentStartPageEpoch, resources::seedExtraModules, ::languageChanged, ::localeChanged,
    )

    /** The dashboard the client's start asks for first. */
    fun startWith(dashboardUrlPath: String?) {
        pathLock.locked { requestedDashboardPath = dashboardUrlPath; dashboardActive = dashboardUrlPath != DefaultPanel.WAITING }
    }

    /** Before the client's first connection: the browser's language and formats, and HA's strings as cached. */
    fun beforeFirstConnection(): Unit = storeWriteLock.locked {
        // A start racing close must not reclaim the frontend after close released it.
        if (closed.get()) return@locked
        // A new client may be another Home Assistant, or another user: back to the browser's language and formats
        // until this one's profile answers. A reconnect of this client keeps them, as HA's page does.
        HaLocale.newProfile()
        // HA's frontend strings as this HA served them last time, until it answers (or when it can't be reached).
        // This client's requests are the ones that install strings from now on (a retired one's late download doesn't).
        words.claim(resources::onStartPage)
    }

    /**
     * A connection authenticated: what HA tells once per connection, up to the dashboard's config (steps 0 to 4 of
     * the client's startup). The client subscribes the entities (5) and then calls [onAuthenticatedAfterEntities].
     */
    fun onAuthenticatedBeforeEntities() {
        clearConnectionAccess()
        resources.onConnectionReset()
        pathLock.locked { hasDelivered = false }
        displayCount.reset()
        // Icons and state labels are this Home Assistant's: a new connection loads them again. Those of the same Home
        // Assistant stay until this connection's answers replace them, so the snapshot below doesn't draw every card
        // with plain names and English states first (another Home Assistant's go at once).
        HaDisplay.connectionTo(origin)
        // How this release writes a duration, before anything is drawn.
        applyLocale { HaLocale.applyConfig(haConfig) }
        // 0. The user's language and formats (HA's translations-mixin subscribes to them on connect), first: the
        // translations asked for below are in that language. Its first event is the current value.
        val languageGen = transport.generation // the startup's words wait for the language on this connection (#1793)
        shared.subscribeOnConnection(languageGen, JSONObject().put("type", "frontend/subscribe_user_data").put("key", "language"),
            onError = { requests.languageKnown(languageGen) }) { ev ->
            applyLocale { HaLocale.applyUserData(ev.optJSONObject("value")) }
            requests.languageKnown(languageGen)
        }
        // The components HA loads from now on, before any request for every component's words goes (#1809).
        requests.followComponents()
        // HA's frontend strings in the language in use now; a profile language arriving asks again. HA may have been updated since
        // the last connection: it's asked again on every one, once the page is there ([FrontendWords]).
        words.ensure(revalidate = true, sameRelease = true)
        // Core config and updates. A refusal also settles a generated panel waiting on this connection.
        val configGen = transport.generation
        initialComponents = null
        core.follow(transport) { config ->
            if (config != null) {
                if (initialComponents?.first != configGen) config.optJSONArray("components")?.let { initialComponents = configGen to it }
                applyLocale { HaLocale.applyConfig(config) }
                listener.onConfig(config)
            }
            if (resources.onCoreConfig(config)) words.ensure(revalidate = true)
            generated.configChanged()
            defaultPanel.check()
            if (pathLock.locked { dashboardActive && retryOnStart == dashboardFetch && !core.dashboardsPending(drawnDashboard == requestedDashboardPath) }) {
                fetchPanels()
                pathLock.locked { if (dashboardActive && retryOnStart == dashboardFetch) fetchDashboard(requestedDashboardPath) }
            }
        }
        // 1. Themes, and their live updates
        themes.followCatalog()
        // 2. Who may see what: the user, then their panels, which decide what HA's frontend opens for them ([mayOpen]), again
        // whenever HA changes its panels (a dashboard added, removed, or made admin only), as HA's frontend's panel collection
        // does. Ahead of the entities, as no dashboard shows before these small answers, and on a slow link they'd wait behind
        // the states of every entity.
        fetchCurrentUser()
        defaultPanel.follow()
        fetchPanels()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "panels_updated")) {
            fetchPanels()
            fetchDashboardList()
        }
        // 3. Dashboard list (for ESPHome Dashboard select), and Lovelace custom card resources (for Tier 3 Micro-Web Islands)
        fetchDashboardList()
        fetchResources()
        // 4. Active dashboard config (and live lovelace_updated notifications)
        refetchDashboard()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "lovelace_updated")) { ev ->
            refetchDashboard()
            val path = ev.optJSONObject("data")?.opt("url_path") as? String
            listener.onDashboardEdited(path?.takeIf { it.isNotEmpty() && it != DEFAULT_DASHBOARD_PANEL })
        }
    }

    /** HA's ws-user.ts uses getUser on subscribe and on ready. It has no event subscription. */
    private fun fetchCurrentUser() {
        val connection = transport.generation
        transport.request(JSONObject().put("type", "auth/current_user"), connection) { res ->
            if (isTransportError(res)) return@request
            val user = res.optJSONObject("result")?.takeIf { res.optBoolean("success") }
            val confirmed = HomeAccess(user ?: JSONObject(), connection)
            val roleChanged = accessLock.locked {
                // Transport retires the old connection's request IDs. A concurrent close also takes this lock.
                if (closed.get() || connection != transport.generation) return@request
                val prev = lastAccount
                account = confirmed
                lastAccount = confirmed
                prev != null && !prev.sameRole(confirmed.user)
            }
            if (roleChanged) generated.userChanged()
            listener.onCurrentUser(confirmed.user)
            releaseHeldForAccess()
            generated.userKnown()
        }
    }

    /** Reads registry [kind] for native cards' names, counted as one display request of connection [gen]. */
    private fun fetchRegistry(kind: HassRegistries.Kind, gen: Int) = displayBatch(gen) { g ->
        if (g != transport.generation) return@displayBatch
        displayCount.count(g)
        transport.request(JSONObject().put("type", kind.command), expectedGen = g) { res ->
            if (g != transport.generation) return@request
            applyRegistryDisplay(kind, g, res)
            settleDisplay(g)
        }
    }

    /**
     * The rest of a connection's startup, after the entity subscription (steps 6 to 8): the user's theme, the display
     * registries, and the islands' registries when one watches.
     */
    fun onAuthenticatedAfterEntities() {
        // 6. The theme the signed-in user picked in their HA profile
        themes.followUser()
        // 7. Display data, after everything the first paint needs: every loaded component's state words in one request
        // (HA's hassConnected), so More Info of any entity has its words, then the entity registry, and the view's icons.
        // In the user's language: sent once it's known, not first in the device's and again in theirs (#1793).
        requests.loadComponentWordsOnceLanguageKnown()
        // The registry counts as one display request: when it is the only one that succeeds, cards still re-render.
        // Sent as one batch: the first answer can't re-render before the other requests are counted.
        displayBatch { gen ->
            registryLock.locked { registryReads.fetch(HassRegistries.Kind.ENTITIES, gen, -1, display = true, initial = true) }
            // Areas, for the area card (its name, icon, picture and sensors), then device names, for HA's default tile names
            // ("<device> <entity>"). That list is long: it waits for the first paint unless something on screen needs it.
            fetchRegistry(HassRegistries.Kind.AREAS, gen)
            deferral.holdDevices(gen) { fetchRegistry(HassRegistries.Kind.DEVICES, gen) }
        }
        // Follow devices and areas too. The entity subscription already precedes its first read.
        follows.watch()
        // 8. The registries web islands read, when one does (they ask on first read): again on every connection.
        registryLock.locked { startRegistries() }
    }

    /** Drops this connection's confirmation while keeping the last confirmed user and panels on screen. */
    private fun clearConnectionAccess() = accessLock.locked {
        account = null
        panelsAnswered = false
        heldForAccess.clear()
    }

    /** The client closed: no user, role or panel list carries over, and the Bubble Card probe stops. */
    fun close() {
        HaFrontend.release(requester)
        accessLock.locked {
            account = null
            lastAccount = null
            panels = null
            panelsAnswered = false
            heldForAccess.clear()
        }
        resources.close()
    }
}

/** Tests: runs as a language change starts, before it forgets the words in the old language (a reconnect then, #1834). */
@Volatile internal var languageChangeSeamForTests: (() -> Unit)? = null
