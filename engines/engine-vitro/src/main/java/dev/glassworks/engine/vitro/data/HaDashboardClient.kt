/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** History point `(timestampEpochSec, numericValue)` for native sparkline/history-graph cards. */
data class HistoryPoint(val epochSec: Double, val value: Double)

/** One entry of a `weather/subscribe_forecast` list: `datetime`, `condition`, high/low temperature and precipitation. */
data class ForecastDay(
    val datetime: String,
    val condition: String?,
    val temperature: Double?,
    val templow: Double?,
    val precipitation: Double?,
    val precipitationProbability: Double?,
) {
    companion object {
        fun parse(o: JSONObject): ForecastDay = ForecastDay(
            datetime = o.optString("datetime", ""),
            condition = o.optString("condition", "").ifEmpty { null },
            temperature = o.optNumber("temperature"),
            templow = o.optNumber("templow"),
            precipitation = o.optNumber("precipitation"),
            precipitationProbability = o.optNumber("precipitation_probability"),
        )

        fun parseList(arr: JSONArray?): List<ForecastDay> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parse) }
        }

        private fun JSONObject.optNumber(key: String): Double? =
            if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null
    }
}

/**
 * Native Home Assistant WebSocket data plane for Vitro.
 *
 * Keeps one long-lived connection over [HaSocket] (`WsHaSocket`), authenticates with the panel's
 * Home Assistant token, fetches Lovelace config + resources + themes, and follows the entities the page
 * asks for ([followEntities], `subscribe_entities`): every entity the shown dashboard references, once per
 * connection, as HA's frontend subscribes once at startup. Pure JVM so it is unit-testable with a scripted
 * fake socket.
 */
class HaDashboardClient(
    private val haBase: String,
    tokenProvider: (force: Boolean, done: (String?) -> Unit) -> Unit,
    private val store: EntityStore,
    connect: (url: String) -> HaSocket = ::connectLongLived,
    private val listener: Listener,
    /** How long the greeting and the auth exchange may take before the connection is dropped and retried. */
    authTimeoutMs: Long = AUTH_TIMEOUT_MS,
    /**
     * How often a live connection is checked (the transport's keep-alive): a `ping` that must be answered within [pongTimeoutMs], and
     * the token asked for again so its consumers get a fresh one before it expires.
     */
    keepAliveMs: Long = KEEP_ALIVE_MS,
    pongTimeoutMs: Long = PONG_TIMEOUT_MS,
    /**
     * How long each retry of a `lovelace/config` that failed with an error that may pass waits ([fetchDashboard]);
     * once they are spent, the error goes to the listener.
     */
    private val configRetryMs: LongArray = CONFIG_RETRY_MS,
    /** A GET's answer (null when unreadable), off the socket's threads: [BubbleModules]' legacy file. */
    private val fileProbe: (url: String) -> BubbleModules.FileProbe? = BubbleModules::probe,
    /**
     * Where the client's timed work runs ([HaWsTransport.schedule]: keep-alive pings and their checks, registry refetches, config
     * retries): runs the block after the delay and says whether it took it. Null, as on a panel: the client's own timer
     * thread. A test passes a clock it moves itself.
     */
    scheduler: ((delayMs: Long, block: () -> Unit) -> Boolean)? = null,
) {
    interface Listener {
        fun onConnected(haVersion: String) {}
        fun onAuthRequired() {}
        /**
         * The dashboards HA's frontend lists for the signed-in user ([mayOpen], decided as the list arrives): once the
         * user and their panels are known too, and again when HA's panels change (`panels_updated`).
         */
        fun onDashboards(dashboards: List<DashboardSummary>) {}
        fun onResources(resources: List<LovelaceResource>) {}
        fun onThemes(catalog: ThemeCatalog) {}
        fun onDashboardConfig(urlPath: String?, config: DashboardConfig) {}

        /**
         * Home Assistant answered `lovelace/config` for [urlPath] with an error ([code]): [CONFIG_NOT_FOUND] for a
         * dashboard with no saved config, which HA's frontend auto-generates, at once; any other (HA still starting, a
         * YAML dashboard that doesn't load) once the client's retries are spent. Only for the dashboard still requested.
         */
        fun onDashboardConfigFailed(urlPath: String?, code: String) {}

        /**
         * HA's frontend wouldn't open the dashboard at [urlPath] for the signed-in user: its panel isn't among the
         * user's (`get_panels`, which leaves an admin-only one out for anyone but an administrator). Home Assistant
         * answers its `lovelace/config` all the same; its frontend is what refuses it, routing the URL to the user's
         * default panel instead. Only for the dashboard still requested: in place of [onDashboardConfig] or
         * [onDashboardConfigFailed], or after a config was handed on, when HA's panels change and it no longer is one.
         */
        fun onDashboardRefused(urlPath: String?) {}

        /**
         * The theme this user picked in HA's profile (`core` user data `selectedTheme`), or `null` to follow the
         * server default. [dark] is the explicit light/dark choice, `null` for auto.
         */
        fun onUserTheme(themeName: String?, dark: Boolean?) {}

        /**
         * The user's language or formats changed ([HaLocale], from `language` user data or HA's time zone), live as
         * HA's frontend applies them: what was drawn with the old ones is drawn again.
         */
        fun onLocaleChanged() {}
        /** `auth/current_user` answered: [user] is now [currentUser]. */
        fun onCurrentUser(user: JSONObject) {}
        /** `get_config` answered on this connection: [config] is now [haConfig]. */
        fun onConfig(config: JSONObject) {}
        fun onDisconnected(reason: String) {}

        /**
         * A service call failed: [message] is the toast HA's frontend shows for it (`hass.callService`'s
         * `notifyOnError`), for 10 s. Any thread.
         */
        fun onServiceCallFailed(message: String) {}
    }

    private val closed = AtomicBoolean(false)

    /**
     * The WebSocket itself ([HaWsTransport]): the connection, its reconnects and keep-alive, ids, requests and
     * subscriptions on the wire. This client is what the messages mean. Its lock order is in [HaWsTransport]'s KDoc.
     */
    private val transport = HaWsTransport(
        haBase = haBase,
        tokenProvider = tokenProvider,
        connect = connect,
        closed = closed,
        authTimeoutMs = authTimeoutMs,
        keepAliveMs = keepAliveMs,
        pongTimeoutMs = pongTimeoutMs,
        scheduler = scheduler,
        events = object : HaWsTransport.Events {
            override fun onAuthenticated(authOk: JSONObject) {
                haVersion = authOk.optString("ha_version", "")
                listener.onConnected(haVersion)
                this@HaDashboardClient.onAuthenticated()
            }

            override fun onAuthRequired() = listener.onAuthRequired()

            override fun onDisconnected(reason: String) = listener.onDisconnected(reason)

            override fun onGenerationEnded(gen: Int) = generationEnded(gen)

            override fun onConnectionEnded(gen: Int) = connectionEnded(gen)
        },
    )

    /** Held while an entity event is applied to [store] and by [close]: no write lands after close() returns. */
    private val storeWriteLock = Any()

    /**
     * The entity subscriptions allowed to write to the store: every part of one [EntitySubs] shares it, and a
     * replacement ([replaceEntitySubs]) makes a new one.
     */
    @Volatile private var entityOwner: Any? = null

    /** Guards every change to the entity subscriptions (startup, view changes and config changes race otherwise). */
    private val entitySubLock = Any()

    /**
     * The `subscribe_entities` live on connection [gen]: their [ids] on the wire, and the entity ids they [cover]
     * together (empty: every entity). Replaced as a whole under [entitySubLock]; a lost connection's no longer counts.
     */
    private class EntitySubs(val gen: Int, val ids: List<Int>, val cover: Set<String>)

    @Volatile private var entitySubs: EntitySubs? = null

    /** The entities the page follows (empty: every entity), asked for again on every connection. */
    @Volatile private var activeEntityFilter: Set<String> = emptySet()

    /** Of [activeEntityFilter], the ones the view on screen needs: a new subscription asks for them first. */
    @Volatile private var priorityEntities: Set<String> = emptySet()

    /**
     * Ids the page follows that aren't entity ids HA accepts ([isValidEntityId]): never sent, as one fails HA's whole
     * `subscribe_entities`, and marked missing at once (HA's frontend shows them as not found).
     */
    @Volatile private var invalidEntities: Set<String> = emptySet()

    /**
     * True once the page has said which entities it follows. Until then nothing is subscribed: an empty
     * [activeEntityFilter] means "every entity" (auto-entities), and on a large Home Assistant that first snapshot can
     * outgrow the socket's message limit before the dashboard's scoped one is asked for. Kept across reconnects.
     */
    @Volatile private var scopeSelected = false
    @Volatile private var requestedDashboardPath: String? = null
    @Volatile var haConfig: JSONObject = JSONObject()
        private set

    /** The version HA's `auth_ok` reported, which the themes carry (HA's base theme follows its frontend release). */
    @Volatile var haVersion: String = ""
        private set

    /** The signed-in HA user from `auth/current_user` (`id`, `name`, `is_admin`, ...); empty until it arrives. */
    @Volatile var currentUser: JSONObject = JSONObject()
        private set

    /**
     * True once `auth/current_user` has answered on this connection: with the user, or with an error, which leaves no
     * user and so no administrator (as HA's frontend has `hass.user` undefined). Each connection asks again: the user
     * may have changed since (another sign-in, a role changed in HA).
     */
    @Volatile private var userKnown = false

    /**
     * `lovelace/dashboards/list` as Home Assistant last answered it on this connection, for the panel's Dashboard select
     * ([Listener.onDashboards]); null until it has, or when it refused. Who may open which is [mayOpen]'s.
     */
    @Volatile var dashboards: List<DashboardSummary>? = null
        private set

    /**
     * The url paths of the panels HA's frontend may route to for this user, from `get_panels` on this connection: HA
     * itself leaves out an admin-only one for anyone but an administrator, with `frontend/update_panel`'s
     * `require_admin` override applied, which `lovelace/dashboards/list` doesn't see. Null until it has answered, or
     * when it refused.
     */
    @Volatile private var panels: Set<String>? = null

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
    private val accessLock = Any()

    /** Answers that wait for HA to say who the user is and which panels they have ([afterAccessKnown]). */
    private val heldForAccess = ArrayList<() -> Unit>()

    private fun accessKnown(): Boolean = userKnown && panelsAnswered

    /**
     * Runs [block] once Home Assistant has said who the user is and which panels they have, now if it has: a dashboard
     * config isn't handed on before Vitro knows whether HA's frontend would show it to this user, and every card is
     * built knowing whether the user is an administrator (HA's error cards show them more).
     */
    private fun afterAccessKnown(block: () -> Unit) {
        synchronized(accessLock) {
            if (!accessKnown()) {
                heldForAccess += block
                return
            }
        }
        block()
    }

    /** Runs what [afterAccessKnown] held, once both answers are in. */
    private fun releaseHeldForAccess() {
        val ready = synchronized(accessLock) {
            if (!accessKnown()) return
            ArrayList(heldForAccess).also { heldForAccess.clear() }
        }
        ready.forEach { it() }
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
        return panel in known
    }

    /**
     * Asks HA for this user's panels (`get_panels`, as HA's frontend does on connect and on every `panels_updated`).
     * Until the answer, configs wait ([afterAccessKnown]); then the dashboard already handed on is checked again.
     */
    private fun fetchPanels() {
        val generation = synchronized(accessLock) {
            panelsAnswered = false
            panelsGeneration.incrementAndGet()
        }
        transport.request(JSONObject().put("type", "get_panels")) { res ->
            // A dropped connection asks again on the reconnect.
            if (isTransportError(res)) return@request
            val result = res.optJSONObject("result")
            val got = if (res.optBoolean("success", false) && result != null) result.keys().asSequence().toSet() else null
            synchronized(accessLock) {
                if (generation != panelsGeneration.get()) return@request
                panels = got
                panelsAnswered = true
            }
            releaseHeldForAccess()
            recheckDelivered()
        }
    }

    /**
     * The dashboard on screen, checked again against the user's panels as they are now: one HA's frontend no longer
     * routes to for this user (it became admin only, or was removed) is refused ([Listener.onDashboardRefused]).
     */
    private fun recheckDelivered() = afterAccessKnown {
        // Read, check and clear as one, under [pathLock] like every write of the claim: a [claimDashboard] on the main
        // thread can't land between them and have its claim cleared. The listener is called after, outside the lock.
        val refused = synchronized(pathLock) {
            if (closed.get() || !dashboardActive || !hasDelivered) return@afterAccessKnown
            val path = deliveredDashboard
            if (path != requestedDashboardPath || mayOpen(path)) return@afterAccessKnown
            hasDelivered = false
            path
        }
        listener.onDashboardRefused(refused)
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

    /** Sends an arbitrary HA WebSocket command (used by Tier 3 custom card `hass.callWS` bridge). */
    fun callWs(msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) {
        val copy = JSONObject(msg.toString())
        val sent = transport.request(copy) { res ->
            if (res.optBoolean("success", false)) {
                done(true, res.opt("result"), null)
            } else {
                done(false, null, res.optJSONObject("error"))
            }
        }
        if (sent <= 0) done(false, null, JSONObject().put("code", DISCONNECTED).put("message", "Not connected"))
    }

    fun start(dashboardUrlPath: String?) {
        synchronized(pathLock) { requestedDashboardPath = dashboardUrlPath }
        if (closed.get()) return
        // A new client may be another Home Assistant, or another user: back to the browser's language and formats
        // until this one's profile answers. A reconnect of this client keeps them, as HA's page does.
        HaLocale.reset()
        // HA's frontend strings as this HA served them last time, until it answers (or when it can't be reached).
        // This client's requests are the ones that install strings from now on (a retired one's late download doesn't).
        origin?.let { HaFrontend.claim(this, it) }
        origin?.let { o -> HaFrontend.ensureCached(this, o, HaLocale.current.language) { if (!closed.get()) listener.onLocaleChanged() } }
        transport.start()
    }

    fun close() {
        // Under the store lock: an entity event already past its `closed` check finishes before this returns.
        synchronized(storeWriteLock) { closed.set(true) }
        // The connection, the writer, the reader's backoff and the timer.
        transport.close()
        bubbleProbeExecutor.shutdownNow()
        held.clear()
    }

    /** Switches the entity subscription to [entityIds] alone, for one view ([followEntities], not additive). */
    fun subscribeViewEntities(entityIds: Set<String>) = followEntities(entityIds)

    /**
     * Follows [entityIds] (empty: every entity) from now on, on this connection and the next ones.
     *
     * [first] are the ones the view on screen needs: a new subscription asks for them on their own first, so their
     * snapshot (and the view's first build, which waits for it) doesn't wait for the rest. The rest follow in a
     * second `subscribe_entities` right after; each entity is asked for once.
     *
     * [additive]: what this connection already follows stays subscribed, and only ids it doesn't follow yet are asked
     * for, in one more `subscribe_entities` (a dashboard config change, an entity an island reads at runtime). Ids no
     * longer wanted stay subscribed until the next connection, unless they outnumber the wanted ones it follows (another
     * dashboard): then the subscription is replaced. Not additive, anything but exactly [entityIds] is replaced (one
     * view's scope). A wish to follow every entity, or to stop, always replaces.
     */
    fun followEntities(entityIds: Set<String>, first: Set<String> = emptySet(), additive: Boolean = false) {
        // HA validates every id of a subscribe_entities (`cv.entity_ids`): one malformed id anywhere on the dashboard
        // would fail the whole command, the view on screen's entities with it. Only valid ones go on the wire; a list
        // of nothing but invalid ids follows nothing, never every entity.
        val (valid, invalid) = entityIds.partition(::isValidEntityId)
        synchronized(entitySubLock) {
            activeEntityFilter = valid.toCollection(LinkedHashSet())
            priorityEntities = first.filterTo(LinkedHashSet(), ::isValidEntityId)
            invalidEntities = invalid.toSet()
            scopeSelected = true
            if (!transport.hasSocket) return
            val live = entitySubs?.takeIf { it.gen == transport.generation }
            if (live == null) return replaceEntitySubs()
            val cover = live.cover
            markInvalidMissing(entityOwner)
            if (followsNothing()) return replaceEntitySubs()
            val entityIds = activeEntityFilter
            when {
                // Every entity is followed already.
                cover.isEmpty() && entityIds.isEmpty() -> Unit
                // From every entity to some, or the other way: one new subscription.
                cover.isEmpty() || entityIds.isEmpty() -> replaceEntitySubs()
                !additive -> if (cover != entityIds) replaceEntitySubs()
                else -> {
                    val added = entityIds.filterTo(LinkedHashSet()) { it !in cover }
                    val stale = cover.count { it !in entityIds }
                    when {
                        stale > cover.size - stale -> replaceEntitySubs()
                        added.isNotEmpty() -> {
                            val id = subscribeEntityPart(added, entityOwner, live.gen)
                            entitySubs = if (id > 0) EntitySubs(live.gen, live.ids + id, cover + added) else null
                        }
                    }
                }
            }
        }
    }

    /**
     * Follows [entityIds] as [followEntities] does (additive, [first] first), only while nothing has picked what this
     * client follows yet: the first dashboard config of a cold start, on the socket's thread, as soon as it lands. The
     * view's states then arrive while the main thread is still busy with the start, and its first build doesn't wait
     * for them (VitroView.holdFirstBuildForStatesMs); the page's own call for that view, later, finds them followed and
     * sends nothing. Returns whether it followed them.
     */
    fun followEntitiesIfUnscoped(entityIds: Set<String>, first: Set<String>): Boolean = synchronized(entitySubLock) {
        if (scopeSelected) return false
        followEntities(entityIds, first, additive = true)
        true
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
    private val pathLock = Any()

    /**
     * The page shows [urlPath] again without asking: an answer still on its way for another path is dropped. The
     * config on screen stays, but whether the user may still open it is checked again ([recheckDelivered]): HA's panels
     * may have changed while the fallback showed, and a check waits for panels being asked for again.
     */
    fun claimDashboard(urlPath: String?) {
        synchronized(pathLock) {
            requestedDashboardPath = urlPath
            dashboardActive = true
            deliveredDashboard = urlPath
            hasDelivered = true
            // A lovelace_updated or reconnect skipped while the fallback showed: the dashboard may have changed.
            if (missedRefetch) fetchDashboard(urlPath)
        }
        recheckDelivered()
    }

    /**
     * A refetch was skipped while the page showed the fallback; the next claim fetches instead of reusing. Cleared
     * only by [dashboardShown], where the page puts a config on screen: an answer dropped on the way leaves it set.
     */
    @Volatile private var missedRefetch = false

    /** The page put the config it got on screen: nothing skipped is owed any more. */
    fun dashboardShown() = synchronized(pathLock) {
        missedRefetch = false
    }

    /** The page left the dashboards for the fallback; the next [fetchDashboard] or [claimDashboard] takes them back. */
    fun releaseDashboard() = synchronized(pathLock) {
        dashboardActive = false
        hasDelivered = false
    }

    /** Fetches the requested dashboard again (reconnect, `lovelace_updated`), unless the page has left the dashboards. */
    private fun refetchDashboard() = synchronized(pathLock) {
        if (dashboardActive) fetchDashboard(requestedDashboardPath) else missedRefetch = true
    }

    /** Bumped by every [fetchDashboard]: the retries of an older one stop. Under [pathLock]. */
    private var dashboardFetch = 0

    /** Loads a different Lovelace dashboard config over the live socket. */
    fun fetchDashboard(urlPath: String?) = synchronized(pathLock) {
        requestedDashboardPath = urlPath
        dashboardActive = true
        requestDashboard(urlPath, ++dashboardFetch, attempt = 0)
    }

    /** Asks for [urlPath]'s config, for fetch [fetch] (its [attempt]th retry). Under [pathLock]. */
    private fun requestDashboard(urlPath: String?, fetch: Int, attempt: Int) {
        val msg = JSONObject().put("type", "lovelace/config")
        if (!urlPath.isNullOrEmpty()) msg.put("url_path", urlPath)
        transport.request(msg) { res ->
            // The connection, not Home Assistant, failed: the reconnect asks again (onAuthenticated). Reporting it
            // would send a dashboard that exists to the fallback as "not found".
            if (isTransportError(res)) return@request
            // An error that may pass (HA still starting answers `unknown_command` until Lovelace is loaded; a passing
            // `home_assistant_error`) is asked again, a few times with more time between: HA's frontend reads the
            // config again too, when its connection is back. Only `config_not_found` means HA has none.
            val code = res.optJSONObject("error")?.optString("code", "").orEmpty()
            if (!res.optBoolean("success", false) && code != CONFIG_NOT_FOUND && attempt < configRetryMs.size) {
                val due = transport.schedule(configRetryMs[attempt]) {
                    synchronized(pathLock) {
                        // Only while it is still the fetch the page waits for: a newer one (a reconnect, another
                        // dashboard, lovelace_updated) or a page gone to the fallback ends the retries.
                        if (closed.get() || !dashboardActive || dashboardFetch != fetch || urlPath != requestedDashboardPath) return@synchronized
                        requestDashboard(urlPath, fetch, attempt + 1)
                    }
                }
                if (due) return@request
            }
            // Nothing is handed on before HA has said whether this user may see the dashboard.
            afterAccessKnown {
                val ok = res.optBoolean("success", false)
                // Whether the answer is still the page's, whether the user may open it, and the claim it makes are one
                // decision under [pathLock]: a [claimDashboard] or [fetchDashboard] for another path on the main thread
                // can't land between them and have its claim overwritten by this stale answer. Listeners run after.
                val allowed = synchronized(pathLock) {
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
                if (!allowed) {
                    listener.onDashboardRefused(urlPath)
                } else if (ok) {
                    val cfgObj = res.optJSONObject("result") ?: JSONObject()
                    listener.onDashboardConfig(urlPath, LovelaceParser.parseDashboard(cfgObj))
                } else {
                    listener.onDashboardConfigFailed(urlPath, res.optJSONObject("error")?.optString("code", "").orEmpty())
                }
            }
        }
    }

    /**
     * Calls a Home Assistant service (e.g., `light.toggle`, `climate.set_temperature`). A call HA turns down, or one
     * that never reaches it, is told as HA's `hass.callService` tells it ([ServiceCallFailure]): the listener's
     * [Listener.onServiceCallFailed] gets the toast's text.
     */
    fun callService(
        domain: String,
        service: String,
        serviceData: JSONObject? = null,
        target: JSONObject? = null,
        done: ((Boolean) -> Unit)? = null,
    ) {
        val msg = JSONObject()
            .put("type", "call_service")
            .put("domain", domain)
            .put("service", service)
        if (serviceData != null) msg.put("service_data", serviceData)
        if (target != null) msg.put("target", target)
        fun answered(res: JSONObject) {
            if (res.optBoolean("success", false)) {
                done?.invoke(true)
                return
            }
            val error = res.optJSONObject("error")
            val lost = error == null || isTransportError(res)
            // HA's frontend: a restart (or a core update) that takes the connection with it did what it was asked.
            if (lost && ServiceCallFailure.willDisconnect(domain, service, serviceData)) {
                done?.invoke(true)
                return
            }
            done?.invoke(false)
            if (!closed.get()) reportServiceFailure(domain, service, if (lost) null else error)
        }
        // Not queued (no connection): the caller hears it now, so an optimistic write rolls back.
        if (transport.request(msg) { res -> answered(res) } <= 0) answered(JSONObject().put("success", false))
    }

    /**
     * Tells the listener HA's toast for a failed call of [domain].[service]: HA's [error] (null: the connection was
     * lost), in the integration's own translated words when it names them (`translation_key`), which are asked for in
     * the user's language as HA's frontend loads them (`exceptions`). Any thread.
     */
    private fun reportServiceFailure(domain: String, service: String, error: JSONObject?) {
        fun tell(translated: String?) {
            if (closed.get()) return
            val text = ServiceCallFailure.message(domain, service, error, translated)
            HaWsTransport.contained("service failure") { listener.onServiceCallFailed(text) }
        }
        val integration = error?.optString("translation_domain").orEmpty()
        val key = error?.optString("translation_key").orEmpty()
        if (integration.isEmpty() || key.isEmpty()) {
            tell(null)
            return
        }
        val ask = JSONObject().put("type", "frontend/get_translations").put("category", "exceptions")
            .put("integration", JSONArray().put(integration)).put("language", HaLocale.current.language)
        val sent = transport.request(ask) { res ->
            val resources = res.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")?.optJSONObject("resources")
            tell(resources?.optString(ServiceCallFailure.exceptionKey(integration, key))?.takeIf { it.isNotEmpty() })
        }
        if (sent <= 0) tell(null)
    }

    /**
     * Fetches numeric history points for [entityIds] over the last [hoursToShow] hours, once, with
     * `history/history_during_period`: the whole window in one answer. (`history/stream`'s first event can leave out
     * a change the recorder hasn't committed yet, which only a later catch-up event carries.) A failed request calls
     * nothing back.
     */
    fun fetchHistory(entityIds: List<String>, hoursToShow: Int = 24, onPoints: (Map<String, List<HistoryPoint>>) -> Unit) {
        if (entityIds.isEmpty()) return
        val nowMs = VitroClock.now()
        val startMs = nowMs - hoursToShow.coerceAtLeast(1) * 3_600_000L
        val msg = JSONObject()
            .put("type", "history/history_during_period")
            .put("entity_ids", JSONArray(entityIds))
            .put("start_time", formatIsoUtc(startMs))
            .put("end_time", formatIsoUtc(nowMs + 60_000L))
            .put("minimal_response", true)
            .put("no_attributes", true)
            .put("significant_changes_only", false)
        transport.request(msg) { res ->
            if (!res.optBoolean("success", false)) return@request
            val statesObj = res.optJSONObject("result") ?: return@request
            val out = LinkedHashMap<String, List<HistoryPoint>>()
            val keys = statesObj.keys()
            while (keys.hasNext()) {
                val eid = keys.next()
                val arr = statesObj.optJSONArray(eid) ?: continue
                val pts = ArrayList<HistoryPoint>(arr.length())
                val numericOnly = eid.startsWith("sensor.") || eid.startsWith("number.") || eid.startsWith("input_number.")
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val raw = if (p.has("s")) p.opt("s") else p.opt("state")
                    val text = raw?.toString()?.trim().orEmpty()
                    val value = text.toDoubleOrNull() ?: if (!numericOnly) parseBinaryState(text) else null
                    if (value != null) pts += HistoryPoint(pointTime(p), value)
                }
                if (pts.isNotEmpty()) out[eid] = pts
            }
            onPoints(out)
        }
    }

    /**
     * The forecast of weather [entityId] (`weather/subscribe_forecast`), held open as HA's weather card holds it: every
     * list the integration pushes reaches [onForecast], on the socket's thread, until the returned handle is called. It
     * is sent again on every new connection ([hold]).
     */
    fun subscribeForecast(entityId: String, forecastType: String = "daily", onForecast: (List<ForecastDay>) -> Unit): () -> Unit {
        val msg = JSONObject()
            .put("type", "weather/subscribe_forecast")
            .put("entity_id", entityId)
            .put("forecast_type", forecastType)
        return hold({ JSONObject(msg.toString()) }, { ev, _ ->
            ev.optJSONArray("forecast")?.let { onForecast(ForecastDay.parseList(it)) }
        }, {})
    }

    private fun parseBinaryState(state: String): Double? = when (state.lowercase(java.util.Locale.ROOT)) {
        "on", "open", "opening", "home", "unlocked", "playing", "heating", "cooling", "active", "detected", "true" -> 1.0
        "off", "closed", "closing", "not_home", "away", "locked", "idle", "paused", "standby", "clear", "false" -> 0.0
        else -> null
    }

    /** Time of a history point: `lu`/`lc` (compressed, epoch seconds) or `last_updated`/`last_changed` (ISO or epoch). */
    private fun pointTime(p: JSONObject): Double {
        for (key in arrayOf("lu", "lc", "last_updated", "last_changed")) {
            val t = EntityStore.parseTimestamp(p.opt(key))
            if (t > 0.0) return t
        }
        return 0.0
    }

    /**
     * Subscribes [msg] (any subscription command, e.g. `todo/item/subscribe`) and hands each of its events to
     * [onEvent], on the socket's thread, until the returned handle is called. With [resubscribe] it is held as HA's
     * frontend holds its subscriptions ([hold]): asked for while the connection is down, it goes out once it is back,
     * and every new connection sends it again. [onError] then runs once, only if Home Assistant rejects it.
     *
     * Without [resubscribe] (a one-off exchange, such as a camera's WebRTC offer) it lives on this connection only:
     * [onError] runs once if Home Assistant rejects it, the connection drops before it starts (its `error`), or with
     * null when it can't be sent. Cancelling with the returned handle never calls it. [onStarted] runs once Home
     * Assistant accepted it (its `result`), unless it was cancelled first: what a web island's `subscribeMessage`
     * resolves on (an island holds its own subscriptions across reconnects, so it asks without [resubscribe]).
     */
    fun subscribeWs(
        msg: JSONObject,
        onEvent: (JSONObject) -> Unit,
        onError: (JSONObject?) -> Unit,
        resubscribe: Boolean = true,
        onStarted: () -> Unit = {},
    ): () -> Unit {
        if (resubscribe) return hold({ JSONObject(msg.toString()) }, { ev, _ -> onEvent(ev) }, onError)
        val subId = transport.subscribeWithId(JSONObject(msg.toString()), onError, onStarted) { _, ev -> onEvent(ev) }
        if (subId <= 0) onError(null)
        return { if (subId > 0) transport.unsubscribe(subId) }
    }

    /**
     * [subscribeWs] held across connections whose [message] is built again for each one (a history window that follows
     * the clock). [onEvent] hears with `first` the first event of each send: a stream that starts again from a fresh
     * window (`history/stream`) drops what it had before taking it in.
     */
    fun subscribeWsFresh(
        message: () -> JSONObject,
        onEvent: (event: JSONObject, first: Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ): () -> Unit = hold(message, onEvent, onError)

    // ---- Held subscriptions (cards') ----

    /**
     * A subscription a card holds for as long as it shows, whatever happens to the connection: HA's frontend
     * (home-assistant-js-websocket, `resubscribe`) sends every live subscription again on a new connection, and so does
     * this client ([onAuthenticated]). [wireId] and [gen] are its id on the connection ([HaWsTransport.generation]) it was last
     * sent on; -1 while it waits for one. Guarded by the object's own lock.
     */
    private class Held(
        val message: () -> JSONObject,
        val onEvent: (JSONObject, Boolean) -> Unit,
        val onError: (JSONObject?) -> Unit,
    ) {
        var wireId = -1
        var gen = -1
        var ended = false
    }

    /** Every held subscription not ended yet, sent or waiting for a connection. */
    private val held: MutableSet<Held> = Collections.newSetFromMap(ConcurrentHashMap<Held, Boolean>())

    private fun hold(
        message: () -> JSONObject,
        onEvent: (JSONObject, Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ): () -> Unit {
        val h = Held(message, onEvent, onError)
        if (closed.get()) return {}
        held += h
        sendHeld(h)
        return { endHeld(h) }
    }

    /** Sends [h] on the connection there is now, unless it is already on it; without one it waits for the next. */
    private fun sendHeld(h: Held) {
        synchronized(h) {
            if (h.ended || closed.get() || !transport.isAuthenticated) return
            val gen = transport.generation
            if (h.wireId > 0 && h.gen == gen) return
            val msg = runCatching { h.message() }.getOrElse { return }
            val first = AtomicBoolean(true)
            // Sent only on connection [gen], checked under the lock a dropped connection takes to end (expectedGen):
            // [h] is on the connection it names, or on none.
            val id = transport.subscribeWithId(msg, onError = { err -> heldFailed(h, err) }, expectedGen = gen) { _, ev ->
                h.onEvent(ev, first.getAndSet(false))
            }
            if (id > 0) {
                h.wireId = id
                h.gen = gen
            }
        }
    }

    /** Home Assistant turned [h] down: it ends, and its owner hears it once. A lost connection only sends it again. */
    private fun heldFailed(h: Held, error: JSONObject?) {
        if (error?.optString("code") in setOf(DISCONNECTED, SEND_FAILED)) return
        synchronized(h) {
            if (h.ended) return
            h.ended = true
        }
        held -= h
        h.onError(error)
    }

    private fun endHeld(h: Held) {
        val wire = synchronized(h) {
            h.ended = true
            h.wireId.takeIf { it > 0 && h.gen == transport.generation }
        }
        held -= h
        wire?.let(transport::unsubscribe)
    }

    /** A new connection: every held subscription goes out on it. */
    private fun resendHeld() {
        // Copied through toArray, not toList(): a card may stop its subscription on another thread meanwhile, and toList()
        // of a one-element set throws when that element goes between its size and next() (#1132).
        for (h in ArrayList(held)) sendHeld(h)
    }

    /** How many held subscriptions are live (tests). */
    internal fun heldCount(): Int = held.size

    /** How many requests wait for their result (tests). */
    internal fun pendingCount(): Int = transport.pendingCount()

    // ---- Registries for web islands ----

    /**
     * Guards the registry feed's state below. Taken before the transport's queue lock (start and stop send), never
     * inside it; the transport never takes it. The end of a connection takes it on its own, after the generation is
     * bumped ([connectionEnded]).
     */
    private val registryLock = Any()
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
     * Registries whose refetch is waiting out [REGISTRY_DEBOUNCE_MS], with the connection it is for: one still waiting
     * for a connection that dropped doesn't swallow the next connection's.
     */
    private val registryDue = Collections.newSetFromMap(ConcurrentHashMap<Pair<HassRegistries.Kind, Int>, Boolean>())

    /**
     * HA's registries as its frontend hands them to cards ([HassRegistries]: `{entities, devices, areas, floors}`), for
     * web islands. Nothing is fetched or subscribed until the first watcher: then the four lists are read and each is
     * read again on its `*_registry_updated` event (debounced, as HA's frontend does), on every connection, until the
     * last handle is called. [onChange] gets the whole set on the socket's thread, now when one is known and on every
     * change; the returned handle stops it.
     */
    fun watchRegistries(onChange: (JSONObject) -> Unit): () -> Unit {
        val now = synchronized(registryLock) {
            registryWatchers += onChange
            startRegistries()
            registriesNow
        }
        now?.let(onChange)
        return {
            synchronized(registryLock) {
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
        for (kind in HassRegistries.Kind.values()) fetchRegistry(kind, gen, epoch, display = false)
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
        synchronized(registryLock) {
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
        registryParts.clear()
        registriesNow = null
    }

    /**
     * Reads [kind] on connection [gen]: into [HaDisplay] with [display] (the cards draw again once it is in), and into
     * the islands' feed of [epoch] (none when -1).
     */
    private fun fetchRegistry(kind: HassRegistries.Kind, gen: Int, epoch: Int, display: Boolean) {
        if (display) displayPending.incrementAndGet()
        // Sent only on connection [gen] (expectedGen): one that ended since sends nothing, and the count is taken back.
        val sent = transport.request(JSONObject().put("type", kind.command), expectedGen = gen) { res ->
            // A read cut off by a dropped connection: the next one reads every registry afresh.
            if (gen != transport.generation) return@request
            if (display) {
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
                if (kind == HassRegistries.Kind.ENTITIES) loadDisplayFor(displayIds())
                settleDisplay()
            }
            if (epoch < 0) return@request
            val (set, watchers) = synchronized(registryLock) {
                if (gen != transport.generation || registryGen != gen || registryEpoch != epoch) return@request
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
        if (sent <= 0 && display) displayPending.decrementAndGet()
    }

    /** A registry changed: read it again once its burst of events is over (an integration reload sends dozens). */
    private fun refetchRegistry(kind: HassRegistries.Kind, gen: Int) {
        val due = kind to gen
        if (!registryDue.add(due)) return
        val scheduled = transport.schedule(REGISTRY_DEBOUNCE_MS) {
            registryDue.remove(due)
            // For the connection still up: native cards' registries always, the islands' feed only while it still
            // runs (the last watcher may have gone meanwhile). Checked and sent under one lock, which stopRegistries()
            // takes too: a stop can't slip in between.
            synchronized(registryLock) {
                if (gen != transport.generation) return@synchronized
                val epoch = if (registryGen == gen) registryEpoch else -1
                val display = kind in DISPLAY_REGISTRIES || (kind == HassRegistries.Kind.FLOORS && floorsFollowedGen == gen)
                if (epoch >= 0 || display) fetchRegistry(kind, gen, epoch, display)
            }
        }
        if (!scheduled) registryDue.remove(due)
    }

    /** Subscribes to HA's server-side Jinja2 `render_template` (for markdown & mushroom-template-card). */
    fun subscribeTemplate(template: String, onRendered: (String) -> Unit): () -> Unit {
        val msg = JSONObject()
            .put("type", "render_template")
            .put("template", template)
        // Held across connections: a template a card shows keeps following HA after a reconnect.
        return hold({ JSONObject(msg.toString()) }, { ev, _ ->
            val rendered = ev.opt("result")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
            onRendered(rendered)
        }, {})
    }

    /**
     * A network came up (Android's network callback, any thread): a reconnect waiting out its backoff tries again
     * now, rather than up to 10 s later. Invisible but for the time it saves. One that comes while a connection is up
     * is noted too (the socket may not know yet that the network under it went), and forgotten once a connection is
     * made again.
     */
    fun networkAvailable() = transport.networkAvailable()

    /**
     * Connection [gen] just ended ([HaWsTransport.Events.onGenerationEnded]: on the reader thread, the generation
     * bumped, before the requests it left waiting fail): its entity subscriptions go, under [registryLock] as when this
     * was one step with the bump. An entity subscription's failure callback, which runs after, finds none, as before.
     * Ignored for any generation but the one that just ended (only the reader calls it, so it always is).
     */
    private fun generationEnded(gen: Int) {
        if (gen != transport.generation - 1) return
        synchronized(registryLock) { entitySubs = null }
    }

    /**
     * The end of connection [gen] (on the reader thread, after its requests failed with `disconnected`, no transport
     * lock held, before the next connection can authenticate): what this client counted for it goes. The generation
     * is already bumped, so the display requests of the old connection settle no more, and the next connection asks
     * for its display data afresh. Under [registryLock], which a registry refetch holds from its generation check
     * through its count and send: a refetch that saw the old generation is done before the reset, and one after sees
     * the new one, so none can raise [displayPending] after it. Ignored for any generation but the one that just
     * ended, as [generationEnded].
     */
    private fun connectionEnded(gen: Int) {
        if (gen != transport.generation - 1) return
        synchronized(registryLock) {
            displayRequested.clear()
            displayPending.set(0)
            displayChanged.set(false)
        }
    }

    /**
     * Asks the token provider for the token now ([force]: a refreshed one), for the consumers its provider tells
     * (the engine's images, island proxy and islands). [done] gets it, or null. Any thread; doesn't block.
     */
    fun refreshToken(force: Boolean, done: (String?) -> Unit) = transport.refreshToken(force, done)

    /** Domains and platforms whose display data (icons, state labels) has been asked for on this connection. */
    // A set over a ConcurrentHashMap through Collections: the map's own key-set view is API 24, the Mirror runs 23.
    private val displayRequested: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val displayPending = java.util.concurrent.atomic.AtomicInteger(0)

    /** Some display data arrived since the last re-render; without it (all refused) there is nothing to redraw. */
    private val displayChanged = AtomicBoolean(false)

    /**
     * Asks HA for the icon and state translations the [entityIds] need (their domains, and the integrations of the
     * ones with a translation key), the way HA's frontend loads them, and re-renders once they've all arrived.
     */
    /**
     * Writes display data ([HaDisplay] is shared by every client) only while this client is open, under the lock
     * close() takes: a client retired mid-callback can't put its server's names into the next one's.
     */
    private fun applyDisplay(write: () -> Unit) = synchronized(storeWriteLock) {
        if (closed.get()) return
        write()
        displayChanged.set(true)
    }

    /**
     * One display request answered. Re-render once all of them are in, and only when some display data arrived: a
     * notification for nothing would look like a state change to every listener.
     */
    private fun settleDisplay() {
        if (displayPending.decrementAndGet() == 0 && displayChanged.getAndSet(false) && !closed.get()) store.renotifyAll()
    }

    /**
     * Sends a batch of display requests ([send]) holding one count of its own: an answer that lands (on the socket's
     * thread) before the batch's last request is counted can't bring [displayPending] to zero, so the cards re-render
     * once when the whole batch is in, not once early and again after. A connection that ended meanwhile reset the
     * count: its batch leaves it alone.
     */
    private inline fun displayBatch(send: () -> Unit) {
        val gen = transport.generation
        displayPending.incrementAndGet()
        try {
            send()
        } finally {
            if (gen == transport.generation) settleDisplay()
        }
    }

    private fun loadDisplayFor(entityIds: Collection<String>) = displayBatch {
        val (domains, platforms) = HaDisplay.missingFor(entityIds)
        val newDomains = domains.filter { displayRequested.add("d:$it") }
        val newPlatforms = platforms.filter { displayRequested.add("p:$it") }
        fun ask(type: String, category: String, names: List<String>, apply: (JSONObject) -> Unit) {
            if (names.isEmpty()) return
            val msg = JSONObject().put("type", type).put("category", category).put("integration", JSONArray(names))
            val language = HaLocale.current.language
            if (type == "frontend/get_translations") msg.put("language", language)
            displayPending.incrementAndGet()
            val gen = transport.generation
            transport.request(msg) { res ->
                if (gen != transport.generation) return@request
                // Words in a language the user has left since: the request in the new one is on its way.
                if (type == "frontend/get_translations" && language != HaLocale.current.language) { settleDisplay(); return@request }
                if (res.optBoolean("success", false)) res.optJSONObject("result")?.let { r -> applyDisplay { apply(r) } }
                settleDisplay()
            }
        }
        ask("frontend/get_icons", "entity_component", newDomains) { HaDisplay.applyIcons(it, true, newDomains) }
        ask("frontend/get_translations", "entity_component", newDomains) { HaDisplay.applyTranslations(it, true, newDomains) }
        ask("frontend/get_icons", "entity", newPlatforms) { HaDisplay.applyIcons(it, false, newPlatforms) }
        ask("frontend/get_translations", "entity", newPlatforms) { HaDisplay.applyTranslations(it, false, newPlatforms) }
    }

    /**
     * Applies a locale update and, when the language changed, asks again for every translation in the new one (the
     * frontend's `_refetchCachedHassTranslations`); the listener draws the view again either way.
     */
    private fun applyLocale(update: () -> Any?) {
        // Under the lock close() takes: an update that passed the check finishes before close() returns, so a
        // retired client can't write its user's locale over the next client's.
        val languageChanged = synchronized(storeWriteLock) {
            if (closed.get()) return
            val before = HaLocale.current
            val zone = HaLocale.timeZone().id
            update()
            // Only what changes a text: HA's own zone arriving while the user keeps the panel's changes nothing.
            if (HaLocale.current == before && HaLocale.timeZone().id == zone) return
            HaLocale.current.language != before.language
        }
        if (languageChanged) languageChanged()
        listener.onLocaleChanged()
    }

    /** The words of a language the user just picked: HA's backend translations again, and its frontend strings. */
    private fun languageChanged() {
        synchronized(storeWriteLock) {
            if (closed.get()) return
            HaDisplay.forgetTranslations()
            displayRequested.removeAll { it.startsWith("d:") || it.startsWith("p:") }
        }
        loadDisplayFor(displayIds())
        ensureStrings()
    }

    /** HA's own origin, where its frontend files are (`http(s)://host:port`). */
    private val origin: String? = runCatching { java.net.URL(haBase).let { "${it.protocol}://${it.authority}" } }.getOrNull()

    /**
     * HA's frontend strings for the user's language, fetched from HA ([HaFrontend]); the view draws again once they
     * are in. A browser language matched again against HA's own list may change the language: its words follow.
     */
    private fun ensureStrings(revalidate: Boolean = false) {
        val o = origin ?: return
        val language = HaLocale.current.language
        HaFrontend.ensure(this, o, language, revalidate) {
            if (closed.get()) return@ensure
            if (HaLocale.current.language != language) languageChanged()
            listener.onLocaleChanged()
        }
    }

    private fun displayIds(): Collection<String> = activeEntityFilter.ifEmpty { store.all().keys }

    private fun onAuthenticated() {
        // Who the user is and which panels they have are this connection's to say: nothing is handed on with the last
        // one's answers. What a dropped connection held goes too: this one asks for it again, and decides afresh.
        synchronized(accessLock) {
            heldForAccess.clear()
            userKnown = false
            panels = null
            panelsAnswered = false
        }
        synchronized(pathLock) { hasDelivered = false }
        displayRequested.clear()
        displayPending.set(0)
        // Icons and state labels are this Home Assistant's: a new connection loads them again. Those of the same Home
        // Assistant stay until this connection's answers replace them, so the snapshot below doesn't draw every card
        // with plain names and English states first (another Home Assistant's go at once).
        HaDisplay.connectionTo(origin)
        // 0. The user's language and formats (HA's translations-mixin subscribes to them on connect), first: the
        // translations asked for below are in that language. Its first event is the current value.
        transport.subscribe(JSONObject().put("type", "frontend/subscribe_user_data").put("key", "language")) { ev ->
            applyLocale { HaLocale.applyUserData(ev.optJSONObject("value")) }
        }
        // HA's frontend strings in the language in use now; a profile language arriving asks again. Every connection
        // reads HA's index again (it may have been upgraded since); an unchanged frontend reuses its cached files.
        ensureStrings(revalidate = true)
        // HA config (unit_system, location_name, time_zone — needed by custom cards reading hass.config, and by
        // `time_zone: server`)
        transport.request(JSONObject().put("type", "get_config")) { res ->
            if (res.optBoolean("success", false)) {
                res.optJSONObject("result")?.let {
                    haConfig = it
                    applyLocale { HaLocale.applyConfig(it) }
                    listener.onConfig(it)
                }
            }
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
        transport.request(JSONObject().put("type", "lovelace/resources")) { res ->
            if (res.optBoolean("success", false)) {
                val arr = res.optJSONArray("result") ?: JSONArray()
                val out = ArrayList<LovelaceResource>(arr.length())
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i) ?: continue
                    val u = r.optString("url", "").ifEmpty { continue }
                    out += LovelaceResource(u, r.optString("type", "module"))
                }
                deliverResources(out)
            } else if (!isTransportError(res)) {
                // Home Assistant refused them: its frontend loads none, and the page that waits for them builds now
                // (VitroView.holdFirstBuildForResourcesMs). A dropped connection asks again when it's back.
                deliverResources(emptyList())
            }
        }
        // 4. Active dashboard config (and live lovelace_updated notifications)
        refetchDashboard()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "lovelace_updated")) {
            refetchDashboard()
        }
        // 5. The entity subscription, once a view has picked its entities (on a reconnect, the last view's).
        if (scopeSelected) resubscribeEntities()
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
            userKnown = true
            releaseHeldForAccess()
        }
        transport.request(JSONObject().put("type", "frontend/get_user_data").put("key", "core")) { res ->
            if (res.optBoolean("success", false)) {
                dispatchUserTheme(res.optJSONObject("result")?.optJSONObject("value"))
            }
        }
        transport.subscribe(JSONObject().put("type", "frontend/subscribe_user_data").put("key", "core")) { ev ->
            dispatchUserTheme(ev.optJSONObject("value"))
        }
        // The user's panels, which decide what HA's frontend opens for them ([mayOpen]), again whenever HA changes its
        // panels (a dashboard added, removed, or made admin only), as HA's frontend's panel collection does.
        fetchPanels()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "panels_updated")) {
            fetchPanels()
            fetchDashboardList()
        }
        // 7. Display data, after everything the first paint needs: the entity registry, then the icons and state
        // translations for the view's entities.
        // The registry counts as one display request: when it is the only one that succeeds, cards still re-render.
        // Sent as one batch: the first answer can't re-render before the other requests are counted.
        val gen = transport.generation
        displayBatch {
            displayPending.incrementAndGet()
            transport.request(JSONObject().put("type", "config/entity_registry/list_for_display")) { res ->
                if (gen != transport.generation) return@request
                if (res.optBoolean("success", false)) res.optJSONObject("result")?.let { r -> applyDisplay { HaDisplay.applyRegistry(r) } }
                loadDisplayFor(displayIds())
                settleDisplay()
            }
            // Device names, for HA's default tile names ("<device> <entity>").
            displayPending.incrementAndGet()
            transport.request(JSONObject().put("type", "config/device_registry/list")) { res ->
                if (gen != transport.generation) return@request
                if (res.optBoolean("success", false)) res.optJSONArray("result")?.let { r -> applyDisplay { HaDisplay.applyDevices(r) } }
                settleDisplay()
            }
            // Areas, for the area card (its name, icon, picture and sensors).
            displayPending.incrementAndGet()
            transport.request(JSONObject().put("type", "config/area_registry/list")) { res ->
                if (gen != transport.generation) return@request
                if (res.optBoolean("success", false)) res.optJSONArray("result")?.let { r -> applyDisplay { HaDisplay.applyAreas(r) } }
                followFloorsIfNeeded(gen)
                settleDisplay()
            }
        }
        // ... and each of the three read again when it changes.
        watchDisplayRegistries()
        // 8. The registries web islands read, when one does (they ask on first read): again on every connection.
        synchronized(registryLock) { startRegistries() }
        // 9. The cards' own subscriptions (templates, forecasts, to-do lists, history streams): the ones the last
        // connection carried, and the ones asked for while it was down.
        resendHeld()
    }

    /** Reads `selectedTheme` (a theme name, or `{theme, dark}`) out of the `core` user data and tells the listener. */
    private fun dispatchUserTheme(value: JSONObject?) {
        var name: String? = null
        var dark: Boolean? = null
        when (val sel = value?.opt("selectedTheme")) {
            is String -> name = sel
            is JSONObject -> {
                name = sel.optString("theme", "")
                if (sel.has("dark") && !sel.isNull("dark")) dark = sel.optBoolean("dark")
            }
        }
        listener.onUserTheme(name?.trim()?.takeIf { it.isNotEmpty() }, dark)
    }

    /** True when the page follows only ids HA can't accept: nothing to subscribe. */
    private fun followsNothing() = activeEntityFilter.isEmpty() && invalidEntities.isNotEmpty()

    /** The invalid ids the page follows: HA will never have them, so they're missing now (under [entitySubLock]). */
    private fun markInvalidMissing(owner: Any?) {
        val invalid = invalidEntities
        if (invalid.isNotEmpty()) store.markSnapshot(invalid, owner)
    }

    /** A new connection: everything the page follows, asked for again ([replaceEntitySubs]). */
    private fun resubscribeEntities() = synchronized(entitySubLock) { replaceEntitySubs() }

    /**
     * Replaces the entity subscriptions with new ones for [activeEntityFilter]: the view's own entities
     * ([priorityEntities]) first when they are fewer than the whole, then the rest. Under [entitySubLock].
     */
    private fun replaceEntitySubs() {
        val gen = transport.generation
        entitySubs?.takeIf { it.gen == gen }?.ids?.forEach { transport.unsubscribe(it) }
        entitySubs = null
        val filter = activeEntityFilter
        // These subscriptions own the store's entity writes from now on; a retired one's events (one the reader
        // already picked up when it was replaced) are dropped, even before subscribe() returns. Switched without the
        // write lock: this runs on the UI thread when the view changes, and the reader can hold that lock for the
        // whole first snapshot (hundreds of ms on a panel). An old event mid-commit finishes its write, and its
        // snapshot mark, keyed to its owner, no longer lands.
        val owner = Any()
        entityOwner = owner
        store.resetSnapshot(owner)
        markInvalidMissing(owner)
        // Only invalid ids: nothing to ask HA for (an empty filter would ask for every entity).
        if (followsNothing()) return
        val head = if (filter.isEmpty()) emptySet() else priorityEntities.filterTo(LinkedHashSet()) { it in filter }
        val parts = if (head.isEmpty() || head.size == filter.size) listOf(filter) else listOf(head, filter.filterTo(LinkedHashSet()) { it !in head })
        val ids = ArrayList<Int>(parts.size)
        for (part in parts) {
            val id = subscribeEntityPart(part, owner, gen)
            // Not sent: the connection is going, and the next one asks for everything again.
            if (id <= 0) return
            ids += id
        }
        entitySubs = EntitySubs(gen, ids, filter)
    }

    /**
     * One `subscribe_entities` for [filter] (empty: every entity), writing to the store while [owner] owns it. Its
     * first event is its snapshot: an entity of [filter] missing from it is gone (deleted while the panel was offline)
     * and leaves the store. Later events are diffs. The wire id, or -1 when it wasn't sent.
     */
    private fun subscribeEntityPart(filter: Set<String>, owner: Any?, gen: Int): Int {
        val msg = JSONObject().put("type", "subscribe_entities")
        if (filter.isNotEmpty()) msg.put("entity_ids", JSONArray(filter.toList()))
        val first = AtomicBoolean(true)
        // Refused by HA: its ids are no longer counted as followed, so the next followEntities asks for them again.
        val onError: (JSONObject?) -> Unit = { _ ->
            synchronized(entitySubLock) {
                val live = entitySubs
                if (live != null && live.gen == gen && live.cover.isNotEmpty() && filter.isNotEmpty()) {
                    val left = live.cover - filter
                    // Nothing left followed: the next followEntities subscribes anew (an empty cover reads as every entity).
                    entitySubs = if (left.isEmpty()) null else EntitySubs(live.gen, live.ids, left)
                }
            }
        }
        return transport.subscribeWithId(msg, onError = onError) { _, ev -> synchronized(storeWriteLock) {
            // Checked under the lock close() takes: a closed client never writes to the (shared) store again.
            if (closed.get() || entityOwner !== owner) return@subscribeWithId
            val isFirst = first.getAndSet(false)
            store.applyCompressedEvent(ev, snapshotScope = if (isFirst) filter else null)
            if (isFirst) {
                store.markSnapshot(filter, owner)
                loadDisplayFor(filter.ifEmpty { store.all().keys })
            }
        } }
    }

    /**
     * Hands [resources] to the listener, with whether Bubble Card modules may restyle Bubble cards here
     * ([BubbleModules]), which only matters, and is only asked, when a resource loads Bubble Card. The three sources are
     * asked in turn, and the first that may hold modules answers.
     */
    private fun deliverResources(resources: List<LovelaceResource>) {
        if (!BubbleModules.loaded(resources)) {
            listener.onResources(LovelaceResourceList(resources, bubbleModules = false))
            return
        }
        val answered = AtomicBoolean(false)
        // An answer that lands after its connection was replaced (a reconnect asked again) is stale: the newer
        // connection's own delivery stands.
        val gen = transport.generation
        fun answer(modules: Boolean) {
            if (!closed.get() && gen == transport.generation && answered.compareAndSet(false, true)) {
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

    companion object {
        /** Error codes this client makes up when the connection fails (HA never sent them). */
        const val DISCONNECTED = "disconnected"

        /** `lovelace/config`'s answer for a dashboard with no saved config: HA's frontend generates one. */
        const val CONFIG_NOT_FOUND = "config_not_found"

        /**
         * The waits between the retries of a `lovelace/config` that failed with another error (about 30 s in all),
         * before it goes to the listener.
         */
        internal val CONFIG_RETRY_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

        /** The default dashboard's panel (`lovelace`), the one a request with no url path opens. */
        const val DEFAULT_DASHBOARD_PANEL = "lovelace"
        const val SEND_FAILED = "send_failed"

        /**
         * Home Assistant's `valid_entity_id` (core `VALID_ENTITY_ID`, homeassistant/core.py): lowercase letters, digits
         * and single underscores, a domain and an object id, neither starting or ending with `_`. `subscribe_entities`
         * refuses the whole command for one id that isn't.
         */
        private val VALID_ENTITY_ID = Regex("^(?!.+__)(?!_)[\\da-z_]+(?<!_)\\.(?!_)[\\da-z_]+(?<!_)$")

        fun isValidEntityId(id: String): Boolean = VALID_ENTITY_ID.matches(id)

        /** A result the client made up for a failed connection, not an answer from Home Assistant. */
        fun isTransportError(res: JSONObject): Boolean =
            !res.optBoolean("success", false) && res.optJSONObject("error")?.optString("code") in setOf(DISCONNECTED, SEND_FAILED)

        /** How long a registry's refetch waits for its burst of update events to end, as HA's frontend debounces its own. */
        internal const val REGISTRY_DEBOUNCE_MS = 500L

        /** The registries native cards draw with ([HaDisplay]), followed on every connection. */
        private val DISPLAY_REGISTRIES = setOf(HassRegistries.Kind.ENTITIES, HassRegistries.Kind.DEVICES, HassRegistries.Kind.AREAS)

        /** Default bound on the greeting and auth exchange; after `auth_ok`, the transport's keep-alive checks the connection. */
        const val AUTH_TIMEOUT_MS = 20_000L

        /** How often a live connection is pinged and the token asked for again (well inside the provider's last minute). */
        const val KEEP_ALIVE_MS = 30_000L

        /** How long a ping may go unanswered, with nothing else heard either, before the connection counts as dead. */
        const val PONG_TIMEOUT_MS = 10_000L

        /** Why a connection the transport's keep-alive gave up on was dropped. */
        const val NO_ANSWER = "No answer from Home Assistant"

        /** Bound on the HTTP upgrade (the `101 Switching Protocols` answer), before the auth watchdog runs. */
        const val UPGRADE_TIMEOUT_MS = 20_000

        /**
         * Long-lived RFC 6455 socket for the dashboard WebSocket. The upgrade answer must come within
         * [upgradeTimeoutMs] (a proxy that accepts TCP and then stalls can't hold the attempt forever): a timer closes
         * the TCP socket if it doesn't, which ends the blocked read. No read timeout is set at all, so an idle dashboard
         * stays connected on `ws` and `wss` alike (a TLS socket keeps the timeout set on it, not on the TCP below);
         * the greeting and auth are bounded by the client's watchdog. [HaSocket.close] aborts: it drops TCP without
         * waiting on a write that holds the socket's write lock (the page disposes on the main thread).
         */
        fun connectLongLived(url: String, upgradeTimeoutMs: Int = UPGRADE_TIMEOUT_MS): HaSocket =
            HaWsTransport.connectLongLived(url, upgradeTimeoutMs)

        private fun formatIsoUtc(epochMs: Long): String {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return fmt.format(java.util.Date(epochMs))
        }
    }
}
