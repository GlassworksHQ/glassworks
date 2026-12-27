/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.CONFIG_NOT_FOUND
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.DEFAULT_DASHBOARD_PANEL
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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
 * a held subscription's monitor → queueLock            (HaDashboardClient)
 * accessLock, sendLock, backoffLock, timerLock, burstLock ([RegistryBursts]), DisplayRequests' lock: leaves
 * end of a connection (reader thread): queueLock, released → registryLock (entity subscriptions dropped)
 *                                      → [requests fail, no lock] → registryLock (display counters reset)
 * ```
 *
 * The ranks of their [OrderedLock]s say the same: the client's six [OrderedLock.CLIENT] (none inside another, `accessLock`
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
) {
    @Volatile private var requestedDashboardPath: String? = null
    @Volatile var haConfig: JSONObject = JSONObject()
        private set

    /** The version HA's `auth_ok` reported, which the themes carry (HA's base theme follows its frontend release). */
    @Volatile var haVersion: String = ""
        private set

    /** `auth_ok` came ([authOk]): the version it reports is [haVersion] from now on. */
    fun authenticated(authOk: JSONObject) {
        haVersion = authOk.optString("ha_version", "")
    }

    /** The signed-in HA user from `auth/current_user` (`id`, `name`, `is_admin`, ...); empty until it arrives. */
    @Volatile var currentUser: JSONObject = JSONObject()
        private set

    /**
     * True once `auth/current_user` has answered on this connection: with the user, or with an error, which leaves no
     * user and so no administrator (as HA's frontend has `hass.user` undefined). Each connection asks again: the user
     * may have changed since (another sign-in, a role changed in HA).
     */
    @Volatile private var userKnown = false

    /** [currentUser]'s `id` from this connection's answer until the connection ends, else null (#3885). */
    @Volatile var knownUserId: String? = null
        private set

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

    /** Guards [heldForAccess]; never held while a held answer runs. */
    private val accessLock = OrderedLock(OrderedLock.CLIENT, "accessLock", leaf = true)

    /** Answers that wait for HA to say who the user is and which panels they have ([afterAccessKnown]). */
    private val heldForAccess = ArrayList<() -> Unit>()

    private fun accessKnown(): Boolean = userKnown && panelsAnswered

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
        ready.forEach { HaWsTransport.contained("held answer") { it() } } // a throw skips no other, nor onAccessKnown
        if (!closed.get()) listener.onAccessKnown() // after the held answers: a config held for this reaches the listener first
    }

    /**
     * Whether HA's frontend opens the dashboard at [urlPath] (the default one, `lovelace`, for none) for the signed-in
     * user: its router (`partial-panel-resolver`) routes only to the user's panels, `get_panels`, and sends any other
     * URL to the user's default panel. An administrator has every panel there is: a path that is none is HA's to answer
     * as not found. With no panels (HA refused them), Vitro can't tell for anyone else: the default dashboard opens,
     * and HA's frontend decides for any other.
     */
    fun mayOpen(urlPath: String?): Boolean {
        if (currentUser.optBoolean("is_admin", false)) return true
        val panel = urlPath?.takeIf { it.isNotEmpty() } ?: DEFAULT_DASHBOARD_PANEL
        val known = panels ?: return panel == DEFAULT_DASHBOARD_PANEL
        return panel in known.components
    }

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
            accessLock.locked {
                if (generation != panelsGeneration.get()) return@request
                panels = got
                panelsAnswered = true
            }
            releaseHeldForAccess()
            recheckDelivered().also { generated.configChanged() } // the Home overview follows `hass.panels`
        }
    }

    /**
     * The dashboard on screen, checked again against the user's panels as they are now: one HA's frontend no longer
     * routes to for this user (it became admin only, or was removed) is refused
     * ([HaDashboardClient.Listener.onDashboardRefused]).
     */
    private fun recheckDelivered() = afterAccessKnown {
        // Read, check and clear as one, under [pathLock] like every write of the claim: a [claimDashboard] on the main
        // thread can't land between them and have its claim cleared. The listener is called after, outside the lock.
        val refused = pathLock.locked {
            if (closed.get() || !dashboardActive || !hasDelivered) return@afterAccessKnown
            val path = deliveredDashboard
            if (path != requestedDashboardPath || mayOpen(path)) return@afterAccessKnown
            hasDelivered = false
            path
        }
        listener.onDashboardRefused(refused)
    }

    private val resourceRevision = AtomicInteger()

    fun fetchResources() {
        val revision = resourceRevision.incrementAndGet()
        transport.request(JSONObject().put("type", "lovelace/resources")) { res ->
            if (revision != resourceRevision.get() || isTransportError(res)) return@request
            // A refusal releases the waiting view with no resources. A disconnect retries on reconnect.
            val items = res.optJSONArray("result")?.takeIf { res.optBoolean("success") } ?: JSONArray()
            val resources = (0 until items.length()).mapNotNull { i ->
                val item = items.optJSONObject(i) ?: return@mapNotNull null
                val url = item.optString("url", "").ifEmpty { return@mapNotNull null }
                LovelaceResource(url, item.optString("type", "module"))
            }
            deliverResources(resources, revision)
        }
    }

    /** `lovelace/dashboards/list`, for the panel's Dashboard select: the user's dashboards, once their panels are known. */
    private fun fetchDashboardList() {
        transport.request(JSONObject().put("type", "lovelace/dashboards/list")) { res ->
            if (!res.optBoolean("success", false)) return@request
            val arr = res.optJSONArray("result") ?: JSONArray()
            val out = ArrayList<DashboardSummary>(arr.length())
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                val path = d.optString("url_path", "").ifEmpty { continue }
                out += DashboardSummary(
                    urlPath = path,
                    title = d.optString("title", path),
                    icon = d.optString("icon", "").ifEmpty { null },
                    requireAdmin = d.optBoolean("require_admin", false),
                )
            }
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

    /**
     * The page shows [urlPath] again without asking: an answer still on its way for another path is dropped. The
     * config on screen stays, but whether the user may still open it is checked again ([recheckDelivered]): HA's panels
     * may have changed while the fallback showed, and a check waits for panels being asked for again.
     */
    fun claimDashboard(urlPath: String?) {
        val rerun = pathLock.locked {
            requestedDashboardPath = urlPath; dashboardActive = true; deliveredDashboard = urlPath; hasDelivered = true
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
        missedRefetch = false
    }

    /** The page left the dashboards for the fallback; the next [fetchDashboard] or [claimDashboard] takes them back. */
    fun releaseDashboard() {
        val fetch = pathLock.locked {
            dashboardActive = false
            hasDelivered = false
            dashboardFetch
        }
        // A generated dashboard isn't regenerated while the fallback shows: coming back fetches and generates it again.
        if (generated.stop(fetch)) pathLock.locked { missedRefetch = true }
    }

    /** The dashboards HA's frontend makes up itself (no config, `original-states`, the Home panel), made here instead. */
    private val generated = GeneratedDashboards(transport, ::watchRegistries, { haConfig }, { currentUser }, { panels?.components }, { panelsAnswered })

    /** Whether [urlPath] is still the dashboard the page shows: a generated config for another one goes nowhere. */
    private fun stillShown(urlPath: String?) = !closed.get() && dashboardActive && requestedDashboardPath == urlPath

    /**
     * [urlPath] has no saved config: HA's frontend shows its default view, except for the default dashboard when HA
     * has no `lovelace` dashboard (`ha-panel-lovelace.ts` `_fetchConfig`): that goes to the Home panel (#1855). A
     * path that is no Lovelace dashboard ([isPanel]: one deleted since, panels refused, HA's `/light`) is HA's to draw.
     */
    private fun noConfig(urlPath: String?, fetch: Int) {
        val path = urlPath?.ifEmpty { null } ?: DEFAULT_DASHBOARD_PANEL
        if (path != DEFAULT_DASHBOARD_PANEL) {
            return if (isPanel(path)) listener.onDashboardConfig(urlPath, GeneratedDashboards.defaultConfig())
            else listener.onDashboardConfigFailed(urlPath, CONFIG_NOT_FOUND)
        }
        transport.request(JSONObject().put("type", "lovelace/dashboards/list")) { res ->
            // The connection, not HA, failed: the reconnect fetches the dashboard again. A newer fetch has its own answer.
            if (isTransportError(res) || !stillShown(urlPath) || pathLock.locked { dashboardFetch != fetch }) return@request
            // A list HA refused is no proof there's no `lovelace` dashboard: its error, tried again on the next connection.
            val list = res.takeIf { it.optBoolean("success", false) }?.optJSONArray("result") ?: return@request listener
                .onDashboardConfigFailed(urlPath, res.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" })
            val has = (0 until list.length()).any { list.optJSONObject(it)?.optString("url_path") == DEFAULT_DASHBOARD_PANEL }
            if (has) listener.onDashboardConfig(urlPath, GeneratedDashboards.defaultConfig()) else listener.onSentToHomePanel(urlPath)
        }
    }

    /** Fetches the requested dashboard again (reconnect, `lovelace_updated`), unless the page has left the dashboards. */
    private fun refetchDashboard() = pathLock.locked {
        if (dashboardActive) fetchDashboard(requestedDashboardPath) else missedRefetch = true
    }

    /** Bumped by every [fetchDashboard]: the retries of an older one stop. Under [pathLock]. */
    private var dashboardFetch = 0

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
            if (!res.optBoolean("success", false) && code != CONFIG_NOT_FOUND && code != HaOversize.CODE && attempt < configRetryMs.size) {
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
            // Nothing is handed on before HA has said whether this user may see the dashboard.
            afterAccessKnown {
                val ok = res.optBoolean("success", false)
                // Whether the answer is still the page's, whether the user may open it, and the claim it makes are one
                // decision under [pathLock]: a [claimDashboard] or [fetchDashboard] for another path on the main thread
                // can't land between them and have its claim overwritten by this stale answer. Listeners run after.
                val allowed = pathLock.locked {
                    // An answer for a dashboard the page has since moved away from must not replace the current one.
                    if (closed.get() || !dashboardActive || urlPath != requestedDashboardPath) return@afterAccessKnown
                    // A retry's answer is its fetch's alone: a newer fetch of the same dashboard, started while this
                    // one waited (here, for the user's access), has its own answer coming.
                    if (attempt > 0 && dashboardFetch != fetch) return@afterAccessKnown
                    val allowed = mayOpen(urlPath)
                    deliveredDashboard = urlPath
                    hasDelivered = allowed && ok
                    allowed
                }
                val cfgObj = res.optJSONObject("result") ?: JSONObject()
                if (!allowed || !ok || !generated.generates(cfgObj, urlPath)) generated.stop(fetch)
                val code = res.optJSONObject("error")?.optString("code", "").orEmpty()
                when {
                    !allowed -> listener.onDashboardRefused(urlPath)
                    ok && generated.generates(cfgObj, urlPath) -> generated.start(fetch, urlPath, cfgObj, { stillShown(urlPath) },
                        { listener.onDashboardConfig(urlPath, it) }, { listener.onDashboardConfigFailed(urlPath, it) })
                    ok -> DashboardConfigRead.deliver(listener, urlPath, cfgObj)
                    code == CONFIG_NOT_FOUND -> noConfig(urlPath, fetch)
                    else -> listener.onDashboardConfigFailed(urlPath, code)
                }
            }
        }
        GeneratedDashboards.requestConfig(transport, urlPath, msg, answer)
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
                if (registryWatchers.remove(onChange) && registryWatchers.isEmpty()) stopRegistries()
            }
        }
    }

    /** Starts the feed on this connection when someone watches and it doesn't run yet. Under [registryLock]. */
    private fun startRegistries() {
        val gen = transport.generation
        if (registryWatchers.isEmpty() || !transport.isAuthenticated || registryGen == gen) return
        registryGen = gen
        val epoch = ++registryEpoch
        registryParts.clear()
        // The registries native cards draw with have their events on every connection ([watchDisplayRegistries]), and
        // a refetch of one feeds the islands too. Only the floors' are the islands' alone.
        registrySubs = HassRegistries.Kind.values().filter { it !in DISPLAY_REGISTRIES }.map { kind ->
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", kind.event), expectedGen = gen) {
                refetchRegistry(kind, gen)
            }
        }.filter { it > 0 }
        for (kind in HassRegistries.Kind.values()) fetchRegistry(kind, gen, epoch, display = false, initial = true)
    }

    /**
     * The entity, device and area registries' update events, on every connection: native cards draw names, display
     * precision, translated states and areas from them ([HaDisplay]), and HA's frontend follows them all the time
     * (`subscribeEntityRegistryDisplay`, the device and area collections). Each change reads that registry again.
     */
    private fun watchDisplayRegistries() {
        val gen = transport.generation
        for (kind in DISPLAY_REGISTRIES) {
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", kind.event)) { refetchRegistry(kind, gen) }
        }
    }

    /** The connection whose floors native names follow ([followFloorsIfNeeded]); -1 for none. */
    @Volatile private var floorsFollowedGen = -1

    /**
     * Floor names, for a card `name` that names its entity's floor (HA's name picker): read and followed on connection
     * [gen] once an area is on a floor (at startup, or when an area update puts one there), never otherwise. A floor's
     * change reads them again ([refetchRegistry]).
     */
    private fun followFloorsIfNeeded(gen: Int) {
        if (HaDisplay.areas.values.none { it.floorId != null }) return
        registryLock.locked {
            if (gen != transport.generation || floorsFollowedGen == gen) return
            floorsFollowedGen = gen
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", HassRegistries.Kind.FLOORS.event), expectedGen = gen) {
                refetchRegistry(HassRegistries.Kind.FLOORS, gen)
            }
            fetchRegistry(HassRegistries.Kind.FLOORS, gen, -1, display = true)
        }
    }

    /** Stops the feed and forgets the registries: nobody watches. Under [registryLock]. */
    private fun stopRegistries() {
        if (registryGen == transport.generation) registrySubs.forEach(transport::unsubscribe)
        registrySubs = emptyList()
        registryGen = -1
        if (initialEntities?.epoch == registryEpoch) initialEntities = null
        registryParts.clear()
        registriesNow = null
    }

    /** The two startup consumers can arrive in either order. Share only an outstanding read, never its data. */
    private class RegistryRead(val gen: Int, var epoch: Int, var display: Boolean)
    private var initialEntities: RegistryRead? = null
    private var lastEntityRefresh = -1

    /**
     * Under [registryLock]. Reads [kind] into [HaDisplay] with [display] and into the feed of [epoch] (none when -1).
     * The initial compact entity list is the same for both. A change event always starts a separate refresh.
     */
    private fun fetchRegistry(kind: HassRegistries.Kind, gen: Int, epoch: Int, display: Boolean, initial: Boolean = false) {
        if (display && !displayCount.count(gen)) return
        val read = RegistryRead(gen, epoch, display)
        val share = initial && kind == HassRegistries.Kind.ENTITIES
        if (share) {
            val waiting = initialEntities
            if (waiting != null && waiting.gen == gen && waiting.display != display) {
                waiting.display = true
                if (!display) waiting.epoch = epoch
                initialEntities = null
                return
            }
            initialEntities = read
        }
        val sent = transport.request(JSONObject().put("type", kind.command), expectedGen = gen) { res ->
            if (gen != transport.generation) return@request
            if (kind == HassRegistries.Kind.ENTITIES) {
                // Close the join window before callbacks. An older reply must not undo a successful refresh.
                val late = registryLock.locked {
                    if (initialEntities === read) initialEntities = null
                    val id = res.getInt("id")
                    if (!initial && res.optBoolean("success")) lastEntityRefresh = maxOf(lastEntityRefresh, id)
                    id < lastEntityRefresh
                }
                if (late) {
                    if (read.display) settleDisplay(gen)
                    return@request
                }
            }
            // The feed must still get its reply if applying display data or notifying a card throws.
            if (read.display) HaWsTransport.contained("registry display") {
                try {
                    if (res.optBoolean("success", false)) applyDisplay {
                        when (kind) {
                            HassRegistries.Kind.ENTITIES -> res.optJSONObject("result")?.let(HaDisplay::applyRegistry)
                            HassRegistries.Kind.DEVICES -> res.optJSONArray("result")?.let(HaDisplay::applyDevices)
                            HassRegistries.Kind.AREAS -> res.optJSONArray("result")?.let(HaDisplay::applyAreas)
                            HassRegistries.Kind.FLOORS -> res.optJSONArray("result")?.let(HaDisplay::applyFloors)
                        }
                    }
                    // An area put on a floor: its name needs the floors, read now if they aren't followed yet.
                    if (kind == HassRegistries.Kind.AREAS) followFloorsIfNeeded(gen)
                    // A new entity may be of an integration whose icons and state words aren't in yet.
                    if (kind == HassRegistries.Kind.ENTITIES) { requests.registryLoaded(gen); loadDisplayFor(displayIds()) }
                } finally {
                    settleDisplay(gen)
                }
            }
            if (read.epoch < 0) return@request
            val (set, watchers) = registryLock.locked {
                if (gen != transport.generation || registryGen != gen || registryEpoch != read.epoch) return@request
                // A refused list (an older Home Assistant without floors) counts as empty; a failed refetch keeps the
                // last answer.
                if (res.optBoolean("success", false)) registryParts[kind] = res.opt("result")
                else if (kind !in registryParts) registryParts[kind] = null
                if (registryParts.size < HassRegistries.Kind.values().size) return@request
                val built = HassRegistries.build(registryParts)
                registriesNow = built
                built to registryWatchers.toList()
            }
            watchers.forEach { it(set) }
        }
        // Not sent (the connection is going): nothing will settle it.
        if (sent <= 0) {
            if (initialEntities === read) initialEntities = null
            if (display) settleDisplay(gen)
        }
    }

    /** Each registry's refetch, once its burst of update events is over ([RegistryBursts]). */
    private val bursts = RegistryBursts(transport, ::readRegistryAgain)

    /** A registry changed: read it again once its burst of events is over ([RegistryBursts.refetch]). */
    private fun refetchRegistry(kind: HassRegistries.Kind, gen: Int) {
        if (kind == HassRegistries.Kind.ENTITIES) registryLock.locked { if (initialEntities?.gen == gen) initialEntities = null }
        bursts.refetch(kind, gen)
    }

    /** [kind]'s burst on connection [gen] is over: read it once, for whoever still wants it there. */
    private fun readRegistryAgain(kind: HassRegistries.Kind, gen: Int) {
        // For the connection still up: native cards' registries always, the islands' feed only while it still runs
        // (the last watcher may have gone meanwhile). Checked and sent under one lock, which stopRegistries() takes
        // too: a stop can't slip in between.
        registryLock.locked {
            if (gen != transport.generation) return
            val epoch = if (registryGen == gen) registryEpoch else -1
            val display = kind in DISPLAY_REGISTRIES || (kind == HassRegistries.Kind.FLOORS && floorsFollowedGen == gen)
            if (epoch >= 0 || display) fetchRegistry(kind, gen, epoch, display)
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
        knownUserId = null
        registryLock.locked {
            initialEntities = null
            lastEntityRefresh = -1
            displayCount.reset()
            displayChanged.set(false)
        }
        generated.connectionEnded()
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
    fun loadDisplayFor(entityIds: Collection<String>): Unit = displayBatch { gen -> requests.load(gen, entityIds) }

    /** The display requests ([DisplayRequests]): every component's words at connect, the rest per domain. */
    private val requests = DisplayRequests(transport, displayCount, { write -> applyDisplay(write) }, ::settleDisplay) { gen ->
        // Not for the last answer out: its settle tells every listener, the waiting sheets' too, once (#1808 review).
        if (!closed.get() && !displayCount.isLast(gen)) store.renotifyWordsIn()
    }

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
    private fun localeChanged() = listener.onLocaleChanged().also { generated.configChanged() }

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
        ensureStrings()
    }

    /** HA's own origin, where its frontend files are (`http(s)://host:port`). */
    private val origin: String? = runCatching { java.net.URL(haBase).let { "${it.protocol}://${it.authority}" } }.getOrNull()

    /** HA's strings for the user's language ([HaFrontend]), then the view draws again; a language HA matched anew too. */
    private fun ensureStrings(revalidate: Boolean = false) {
        val o = origin ?: return
        val language = HaLocale.current.language
        HaFrontend.ensure(requester, o, language, revalidate) {
            if (closed.get()) return@ensure
            if (HaLocale.current.language != language) languageChanged()
            localeChanged()
        }
    }

    /** The dashboard the client's start asks for first. */
    fun startWith(dashboardUrlPath: String?) {
        pathLock.locked { requestedDashboardPath = dashboardUrlPath }
    }

    /** Before the client's first connection: the browser's language and formats, and HA's strings as cached. */
    fun beforeFirstConnection() {
        // A new client may be another Home Assistant, or another user: back to the browser's language and formats
        // until this one's profile answers. A reconnect of this client keeps them, as HA's page does.
        HaLocale.reset()
        // HA's frontend strings as this HA served them last time, until it answers (or when it can't be reached).
        // This client's requests are the ones that install strings from now on (a retired one's late download doesn't).
        origin?.let { HaFrontend.claim(requester, it) }
        origin?.let { o -> HaFrontend.ensureCached(requester, o, HaLocale.current.language) { if (!closed.get()) localeChanged() } }
    }

    /**
     * A connection authenticated: what HA tells once per connection, up to the dashboard's config (steps 0 to 4 of
     * the client's startup). The client subscribes the entities (5) and then calls [onAuthenticatedAfterEntities].
     */
    fun onAuthenticatedBeforeEntities() {
        // Who the user is and which panels they have are this connection's to say: nothing is handed on with the last
        // one's answers. What a dropped connection held goes too: this one asks for it again, and decides afresh.
        accessLock.locked {
            heldForAccess.clear()
            userKnown = false
            knownUserId = null
            panels = null
            panelsAnswered = false
        }
        pathLock.locked { hasDelivered = false }
        displayCount.reset()
        // Icons and state labels are this Home Assistant's: a new connection loads them again. Those of the same Home
        // Assistant stay until this connection's answers replace them, so the snapshot below doesn't draw every card
        // with plain names and English states first (another Home Assistant's go at once).
        HaDisplay.connectionTo(origin)
        // 0. The user's language and formats (HA's translations-mixin subscribes to them on connect), first: the
        // translations asked for below are in that language. Its first event is the current value.
        val languageGen = transport.generation // the startup's words wait for the language on this connection (#1793)
        transport.subscribeWithId(JSONObject().put("type", "frontend/subscribe_user_data").put("key", "language"),
            onError = { requests.languageKnown(languageGen) }) { _, ev ->
            applyLocale { HaLocale.applyUserData(ev.optJSONObject("value")) }
            requests.languageKnown(languageGen)
        }
        // The components HA loads from now on, before any request for every component's words goes (#1809).
        requests.followComponents()
        // HA's frontend strings in the language in use now; a profile language arriving asks again. Every connection
        // reads HA's index again (it may have been upgraded since); an unchanged frontend reuses its cached files.
        ensureStrings(revalidate = true)
        // HA config (unit_system, location_name, time_zone — needed by custom cards reading hass.config, and by
        // `time_zone: server`)
        // ... and again whenever it changes (Home Assistant has started: the Home panel's dashboard follows it).
        HaCoreConfig.follow(transport) {
            haConfig = it
            applyLocale { HaLocale.applyConfig(it) }
            listener.onConfig(it)
            generated.configChanged()
        }
        // 1. Themes
        transport.request(JSONObject().put("type", "frontend/get_themes")) { res ->
            if (res.optBoolean("success", false)) {
                listener.onThemes(ThemeCatalog.parse(res.optJSONObject("result"), haVersion))
            }
        }
        // Subscribe to live theme updates
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "themes_updated")) {
            transport.request(JSONObject().put("type", "frontend/get_themes")) { res ->
                if (res.optBoolean("success", false)) {
                    listener.onThemes(ThemeCatalog.parse(res.optJSONObject("result"), haVersion))
                }
            }
        }
        // 2. Dashboard list (for ESPHome Dashboard select)
        fetchDashboardList()
        // 3. Lovelace custom card resources (for Tier 3 Micro-Web Islands)
        fetchResources()
        // 4. Active dashboard config (and live lovelace_updated notifications)
        refetchDashboard()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "lovelace_updated")) { ev ->
            refetchDashboard()
            val path = ev.optJSONObject("data")?.opt("url_path") as? String
            listener.onDashboardEdited(path?.takeIf { it.isNotEmpty() && it != DEFAULT_DASHBOARD_PANEL })
        }
    }

    /**
     * The rest of a connection's startup, after the entity subscription (steps 6 to 8): the user, their theme and
     * panels, the display registries, and the islands' registries when one watches.
     */
    fun onAuthenticatedAfterEntities() {
        // 6. The signed-in user and the theme they picked in their HA profile (kept after the steps above)
        transport.request(JSONObject().put("type", "auth/current_user")) { res ->
            // A dropped connection asks again on the reconnect.
            if (isTransportError(res)) return@request
            // A refusal leaves no user, not the last one: no administrator.
            if (!res.optBoolean("success", false) || res.optJSONObject("result") == null) currentUser = JSONObject()
            if (res.optBoolean("success", false)) {
                res.optJSONObject("result")?.let {
                    currentUser = it
                    listener.onCurrentUser(it)
                }
            }
            knownUserId = currentUser.optString("id", "").ifEmpty { null }
            userKnown = true
            releaseHeldForAccess()
        }
        // data/theme.ts and themes-mixin.ts: a null value keeps the local choice. An empty object
        // returns to the server defaults. A late initial read must not overwrite a newer live choice.
        var liveTheme = false
        transport.request(JSONObject().put("type", "frontend/get_user_data").put("key", "theme")) { res ->
            if (!liveTheme && res.optBoolean("success")) {
                res.optJSONObject("result")?.optJSONObject("value")?.let { listener.onUserTheme(ProfileTheme.parse(it)) }
            }
        }
        transport.subscribe(JSONObject().put("type", "frontend/subscribe_user_data").put("key", "theme")) { ev ->
            // Even a null event supersedes the initial read, while preserving the local choice.
            liveTheme = true
            ev.optJSONObject("value")?.let { listener.onUserTheme(ProfileTheme.parse(it)) }
        }
        // The user's panels, which decide what HA's frontend opens for them ([mayOpen]), again whenever HA changes its
        // panels (a dashboard added, removed, or made admin only), as HA's frontend's panel collection does.
        fetchPanels()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "panels_updated")) {
            fetchPanels()
            fetchDashboardList()
        }
        // 7. Display data, after everything the first paint needs: every loaded component's state words in one request
        // (HA's hassConnected), so More Info of any entity has its words, then the entity registry, and the view's icons.
        // In the user's language: sent once it's known, not first in the device's and again in theirs (#1793).
        requests.loadComponentWordsOnceLanguageKnown()
        // The registry counts as one display request: when it is the only one that succeeds, cards still re-render.
        // Sent as one batch: the first answer can't re-render before the other requests are counted.
        displayBatch { gen ->
            registryLock.locked { fetchRegistry(HassRegistries.Kind.ENTITIES, gen, -1, display = true, initial = true) }
            // Device names, for HA's default tile names ("<device> <entity>").
            displayCount.count(gen)
            transport.request(JSONObject().put("type", "config/device_registry/list")) { res ->
                if (gen != transport.generation) return@request
                if (res.optBoolean("success", false)) res.optJSONArray("result")?.let { r -> applyDisplay { HaDisplay.applyDevices(r) } }
                settleDisplay(gen)
            }
            // Areas, for the area card (its name, icon, picture and sensors).
            displayCount.count(gen)
            transport.request(JSONObject().put("type", "config/area_registry/list")) { res ->
                if (gen != transport.generation) return@request
                if (res.optBoolean("success", false)) res.optJSONArray("result")?.let { r -> applyDisplay { HaDisplay.applyAreas(r) } }
                followFloorsIfNeeded(gen)
                settleDisplay(gen)
            }
        }
        // ... and each of the three read again when it changes.
        watchDisplayRegistries()
        // 8. The registries web islands read, when one does (they ask on first read): again on every connection.
        registryLock.locked { startRegistries() }
    }

    /**
     * Hands [resources] to the listener, with whether Bubble Card modules may restyle Bubble cards here
     * ([BubbleModules]), which only matters, and is only asked, when a resource loads Bubble Card. The three sources are
     * asked in turn, and the first that may hold modules answers.
     */
    private fun deliverResources(resources: List<LovelaceResource>, revision: Int) {
        if (!BubbleModules.loaded(resources)) {
            listener.onResources(LovelaceResourceList(resources, bubbleModules = false))
            return
        }
        val answered = AtomicBoolean(false)
        // A later reload or reconnect supersedes an outstanding Bubble Card probe.
        val gen = transport.generation
        fun answer(modules: Boolean) {
            if (!closed.get() && gen == transport.generation && revision == resourceRevision.get() && answered.compareAndSet(false, true)) {
                listener.onResources(LovelaceResourceList(resources, modules))
            }
        }
        fun legacyFile() {
            val url = (origin ?: haBase.trimEnd('/')) + BubbleModules.LEGACY_FILE
            try {
                bubbleProbeExecutor.execute { answer(BubbleModules.fileAnswer(fileProbe(url))) }
            } catch (_: RejectedExecutionException) {
                answer(true)
            }
        }
        fun sensor() {
            var subId = -1
            val gotFirst = AtomicBoolean(false)
            subId = transport.subscribeWithId(
                JSONObject().put("type", "subscribe_entities").put("entity_ids", JSONArray().put(BubbleModules.SENSOR)),
                onError = { answer(true) },
            ) { id, ev ->
                if (!gotFirst.compareAndSet(false, true)) return@subscribeWithId
                transport.unsubscribe(id)
                if (BubbleModules.sensorAnswer(ev)) answer(true) else legacyFile()
            }
            if (subId < 0) answer(true)
        }
        val sent = transport.request(JSONObject().put("type", BubbleModules.TOOLS_COMMAND)) { res ->
            if (BubbleModules.toolsAnswer(res)) answer(true) else sensor()
        }
        if (sent < 0) answer(true)
    }

    private val bubbleProbeExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-bubble-probe").apply { isDaemon = true } }

    /** The client closed: the Bubble Card probe stops. */
    fun close() {
        bubbleProbeExecutor.shutdownNow()
    }

    private companion object {
        /** The registries native cards draw with ([HaDisplay]), followed on every connection. */
        val DISPLAY_REGISTRIES = setOf(HassRegistries.Kind.ENTITIES, HassRegistries.Kind.DEVICES, HassRegistries.Kind.AREAS)
    }
}

/** Tests: runs as a language change starts, before it forgets the words in the old language (a reconnect then, #1834). */
@Volatile internal var languageChangeSeamForTests: (() -> Unit)? = null
