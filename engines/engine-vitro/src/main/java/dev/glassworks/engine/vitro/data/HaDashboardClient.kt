/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A lost reply says nothing about whether HA acted on a service request. */
enum class ServiceCallOutcome { ACCEPTED, REFUSED, UNKNOWN }

/** History point `(timestampEpochSec, numericValue)` for native sparkline/history-graph cards. */
data class HistoryPoint(val epochSec: Double, val value: Double)

/**
 * Native Home Assistant WebSocket data plane for Vitro.
 *
 * Keeps one long-lived connection over [HaSocket] (`WsHaSocket`), authenticates with the panel's
 * Home Assistant token, fetches Lovelace config + resources + themes, and follows the entities the page
 * asks for ([followEntities], `subscribe_entities`): every entity the shown dashboard references, once per
 * connection, as HA's frontend subscribes once at startup. Pure JVM so it is unit-testable with a scripted
 * fake socket.
 *
 * The facade over four parts: the WebSocket ([HaWsTransport]); what HA tells once per connection and on change
 * ([HaBootstrapMetadata]: version, config, user and panels, dashboards, resources, themes, language, registries); the
 * entity states ([HaEntitySync]); and, here, the cards' requests and held subscriptions. The lock order across them
 * is in [HaBootstrapMetadata]'s KDoc.
 */
class HaDashboardClient(
    private val haBase: String,
    tokenProvider: (force: Boolean, done: (HaToken) -> Unit) -> Unit,
    private val store: EntityStore,
    connect: (url: String) -> HaSocket = ::connectLongLived,
    private val listener: Listener,
    /** How long the greeting and the auth exchange may take before the connection is dropped and retried. */
    authTimeoutMs: Long = AUTH_TIMEOUT_MS,
    /** How long a handshake waits for its token ([TOKEN_WAIT_MS]); a token that doesn't come is tried again later. */
    tokenWaitMs: Long = TOKEN_WAIT_MS,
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
    /** Process-wide sign-in number (`HaAuth.signInGeneration`) this client was created for; null when untracked. */
    val signIn: Long? = null,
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
        /** Fresh Energy preferences read while the Energy panel is active. */
        fun onEnergyPrefs(prefs: EnergyPrefs) {}
        fun onHomeSettings(settings: JSONObject, version: HomeWelcomeRead.Answer?) {}
        fun homeVersionWanted() = false

        /**
         * Home Assistant answered `lovelace/config` for [urlPath] with an error ([code]): [CONFIG_NOT_FOUND] for a path
         * that is no panel, and the list's error when Overview's check of the dashboard list failed, at once; any other
         * (HA still starting, a YAML dashboard that doesn't load) once the client's retries are spent. Only while requested.
         */
        fun onDashboardConfigFailed(urlPath: String?, code: String) {}

        /** Overview ([urlPath]) has no config and HA no `lovelace` dashboard: HA's frontend goes to `/home` instead. */
        fun onSentToHomePanel(urlPath: String?) {}

        /**
         * HA's frontend wouldn't open the dashboard at [urlPath] for the signed-in user: its panel isn't among the
         * user's (`get_panels`, which leaves an admin-only one out for anyone but an administrator). Home Assistant
         * answers its `lovelace/config` all the same; its frontend is what refuses it, routing the URL to the user's
         * default panel instead. Only for the dashboard still requested: in place of [onDashboardConfig] or
         * [onDashboardConfigFailed], or after a config was handed on, when HA's panels change and it no longer is one.
         */
        fun onDashboardRefused(urlPath: String?) {}

        /**
         * Home Assistant's root (`/`) opens the panel at [path] for this user, now ([DefaultPanel]). [gone]: in place of a
         * default panel the user doesn't have. Not [settled] while it's starting, when that one may still come.
         */
        fun onDefaultPanel(path: String, settled: Boolean, gone: Boolean) {}

        /** The `defaultPanel` an old frontend kept in the browser, for a user and a system without a default. */
        fun storedDefaultPanel(): String? = null

        /** Someone saved the dashboard at [urlPath] (null: the default one), on screen or not (`lovelace_updated`). */
        fun onDashboardEdited(urlPath: String?) {}

        /**
         * Home Assistant has said, on this connection, who the user is and which panels they have ([mayOpen] answers
         * from what it said), after any config that waited for it went to [onDashboardConfig] or [onDashboardRefused].
         * Again when a `panels_updated` brought the panels anew. The socket's thread.
         */
        fun onAccessKnown() {}

        /** Home Assistant's device list as just read for the cards' names, at first and after each change. Under the close fence, so never after [close]: don't call the client from it. The socket's thread. */
        fun onDevices(devices: JSONArray) {}

        /** The signed-in user's theme settings, initially and on each profile change. */
        fun onUserTheme(theme: ProfileTheme) {}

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
         * Every entity's states came over the socket's message limit ([HaOversize]): this Home Assistant has too many to
         * follow at once ([everyEntityTooLarge]). The views that need every entity go to HA's frontend; the rest stay
         * native. Once per client, on the socket's thread.
         */
        fun onEveryEntityTooLarge() {}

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
    private val transport: HaWsTransport = HaWsTransport(
        haBase = haBase,
        tokenProvider = tokenProvider,
        connect = connect,
        closed = closed,
        authTimeoutMs = authTimeoutMs,
        tokenWaitMs = tokenWaitMs,
        keepAliveMs = keepAliveMs,
        pongTimeoutMs = pongTimeoutMs,
        scheduler = scheduler,
        events = object : HaWsTransport.Events {
            override fun onAuthenticated(authOk: JSONObject) {
                metadata.authenticated(authOk)
                listener.onConnected(metadata.haVersion)
                this@HaDashboardClient.onAuthenticated()
            }

            override fun onAuthRequired() = listener.onAuthRequired()

            override fun onDisconnected(reason: String) = listener.onDisconnected(reason)

            override fun onGenerationEnded(gen: Int) = generationEnded(gen)

            override fun onConnectionEnded(gen: Int) = connectionEnded(gen)
        },
    )

    /** Held while an entity event is applied to [store] and by [close]: no write lands after close() returns. */
    private val storeWriteLock = OrderedLock(OrderedLock.CLIENT, "storeWriteLock")

    /**
     * How many display reads (icons, translations, registries for [HaDisplay]) are still out on this connection.
     * Counted, settled and reset by [metadata] alone; held here, where HaDashboardClientLockTest reads it.
     */
    private val displayPending = AtomicInteger(0)

    private val core = HaCoreConfig(onRunning = ::resendHeld, onLoaded = { component -> resendWaiting { it.needs == component } })

    /**
     * What HA tells once per connection and on change ([HaBootstrapMetadata]): its version and config, the user and
     * their panels, the dashboards and the requested one's config, resources, themes, language and strings, and the
     * registries. Its KDoc has the client's lock order.
     */
    private val metadata: HaBootstrapMetadata = HaBootstrapMetadata(
        haBase = haBase,
        store = store,
        transport = transport,
        listener = listener,
        closed = closed,
        storeWriteLock = storeWriteLock,
        displayCount = DisplayCount(displayPending) { transport.generation },
        configRetryMs = configRetryMs,
        fileProbe = fileProbe,
        requester = this,
        displayIds = { entities.displayIds() },
        core = core,
    )

    /** Invoked on the reader thread (under no lock) once every live `subscribe_entities` part has settled. */
    @Volatile internal var onEntitySnapshotsSettled: (() -> Unit)? = null

    /** The entity states ([HaEntitySync]): followed ids, `subscribe_entities`, and snapshots written to [store]. */
    private val entities: HaEntitySync = HaEntitySync(
        store = store,
        transport = transport,
        closed = closed,
        storeWriteLock = storeWriteLock,
        separateFailures = { HaRelease.has(HaChange.ENTITY_LOADING, metadata.haVersion) },
        onSnapshot = { ids -> metadata.loadDisplayFor(ids) },
        onEveryEntityTooLarge = { listener.onEveryEntityTooLarge() },
        onSnapshotsSettled = { onEntitySnapshotsSettled?.invoke() },
        onStates = {
            resendWaiting { h -> store.deliveredVersion(h.needs) > h.seen && store.delivered(h.needs)?.let { it.state != "unavailable" } == true }
        },
        viewSnapshots = listener as? ViewSnapshotListener,
    )

    /**
     * True once every entity's states came over the socket's message limit ([Listener.onEveryEntityTooLarge]): a wish
     * to follow every entity changes nothing from then on.
     */
    val everyEntityTooLarge: Boolean get() = entities.everyEntityTooLarge

    /** HA's config (`get_config`), as this connection last answered it; empty until it has. */
    val haConfig: JSONObject get() = metadata.haConfig

    /** The version HA's `auth_ok` reported, which the themes carry (HA's base theme follows its frontend release). */
    val haVersion: String get() = metadata.haVersion

    /** The signed-in HA user from `auth/current_user` (`id`, `name`, `is_admin`, ...); empty until it arrives. */
    val currentUser: JSONObject get() = metadata.currentUser

    /** [currentUser]'s `id` while a connection that has named the user lasts; [currentUser] keeps the last confirmed record. */
    val knownUserId: String? get() = metadata.knownUserId

    /**
     * `lovelace/dashboards/list` as Home Assistant last answered it on this connection, for the panel's Dashboard select
     * ([Listener.onDashboards]); null until it has, or when it refused. Who may open which is [mayOpen]'s.
     */
    val dashboards: List<DashboardSummary>? get() = metadata.dashboards
    internal fun fetchResources() = metadata.fetchResources()
    internal fun seedExtraModules(urls: List<String>) = metadata.seedExtraModules(urls)
    internal fun panels() = metadata.panels
    internal fun recheckDashboard(path: String) = metadata.recheckDashboard(path)
    /**
     * Whether HA's frontend opens the dashboard at [urlPath] (the default one, `lovelace`, for none) for the signed-in
     * user: only the user's panels (`get_panels`), every one for an administrator ([HaBootstrapMetadata.mayOpen]).
     */
    fun mayOpen(urlPath: String?): Boolean = metadata.mayOpen(urlPath)

    /** Whether [urlPath]'s dashboard is one of the panels HA listed for this user ([HaBootstrapMetadata.isPanel]). */
    fun isPanel(urlPath: String?): Boolean = metadata.isPanel(urlPath)

    /** Whether [mayOpen] answers from what Home Assistant said on this connection ([Listener.onAccessKnown]). */
    fun accessKnown(): Boolean = metadata.accessKnownNow()

    /** The connection of now: each new one has another number. Null while there's none to send on. */
    val connection: Int? get() = transport.generation.takeIf { transport.isAuthenticated }

    internal data class Connection(val client: HaDashboardClient, val generation: Int) : RegistryConnection {
        override val verifiedAdmin get() = client.connection == generation && client.metadata.adminOn(generation)

        override fun update(message: JSONObject, done: (ServiceCallOutcome, JSONObject?) -> Unit) {
            if (!verifiedAdmin) return done(ServiceCallOutcome.REFUSED, null)
            client.callWs(message, generation) { ok, result, error ->
                val outcome = when {
                    ok -> ServiceCallOutcome.ACCEPTED
                    error == null || error.optString("code") in setOf(DISCONNECTED, SEND_FAILED) -> ServiceCallOutcome.UNKNOWN
                    else -> ServiceCallOutcome.REFUSED
                }
                done(outcome, result as? JSONObject)
            }
        }
    }

    /** Sends an arbitrary HA WebSocket command (used by Tier 3 custom card `hass.callWS` bridge). */
    fun callWs(msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) =
        callWs(msg, null, done)

    private fun callWs(msg: JSONObject, generation: Int?, done: (Boolean, Any?, JSONObject?) -> Unit) {
        val copy = JSONObject(msg.toString())
        val sent = transport.request(copy, generation) { res ->
            if (res.optBoolean("success", false)) {
                done(true, res.opt("result"), null)
            } else {
                done(false, null, res.optJSONObject("error"))
            }
        }
        if (sent <= 0) done(false, null, JSONObject().put("code", DISCONNECTED).put("message", "Not connected"))
    }

    fun start(dashboardUrlPath: String?) {
        metadata.startWith(dashboardUrlPath)
        if (closed.get()) return
        metadata.beforeFirstConnection()
        transport.start()
    }

    fun close() {
        // Under the store lock: an entity event already past its `closed` check finishes before this returns.
        storeWriteLock.locked { closed.set(true) }
        // And a change to the entity subscriptions in progress, outside the store lock ([HaEntitySync.drain]).
        entities.drain()
        // The connection, the writer, the reader's backoff and the timer.
        transport.close()
        metadata.close()
        held.clear()
    }

    /** Switches the entity subscription to [entityIds] alone, for one view ([followEntities], not additive). */
    fun subscribeViewEntities(entityIds: Set<String>?) = followEntities(entityIds)

    /**
     * Follows [entityIds] from now on, on this connection and the next ones: null for every entity, none for an empty set
     * (a dashboard that names no entity must not bring a whole Home Assistant's states to a small panel).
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
    fun followEntities(entityIds: Set<String>?, first: Set<String> = emptySet(), additive: Boolean = false) =
        entities.followEntities(entityIds, first, additive)

    /**
     * Follows [entityIds] beside the page's until the returned handle is called (a More Info dialog's group members):
     * those nothing else follows, in one `subscribe_entities` of their own, on this connection and the next ones. Then it
     * ends, and the states only it brought leave the store. Any thread.
     */
    fun followWhile(entityIds: Set<String>): () -> Unit = entities.followWhile(entityIds)

    /**
     * Asks now for [entityIds]' missing display data (state words, icons), as their snapshot would, for More Info of an
     * entity outside the dashboard's (#1744). True while their words are on their way (connected, still missing). Any thread.
     */
    fun loadDisplayFor(entityIds: Collection<String>): Boolean {
        if (closed.get() || !transport.isAuthenticated) return false
        metadata.loadDisplayFor(entityIds)
        return HaDisplay.wordsMissing(entityIds)
    }

    /**
     * Follows [entityIds] as [followEntities] does (additive, [first] first), only while nothing has picked what this
     * client follows yet: the first dashboard config of a cold start, on the socket's thread, as soon as it lands. The
     * view's states then arrive while the main thread is still busy with the start, and its first build doesn't wait
     * for them (VitroView.holdFirstBuildForStatesMs); the page's own call for that view, later, finds them followed and
     * sends nothing. Returns whether it followed them.
     */
    fun followEntitiesIfUnscoped(entityIds: Set<String>?, first: Set<String>): Boolean =
        entities.followEntitiesIfUnscoped(entityIds, first)

    internal fun allowsRoomLights(generation: Int, ids: JSONArray?) = metadata.allowsRoomLights(generation, ids)
    /** Current entity-scope checks and pending-snapshot status ([HaEntitySync]). */
    internal fun coversEntity(id: String): Boolean = entities.coversEntity(id)
    internal fun coversAny(ids: Set<String>): Boolean = entities.coversAny(ids)
    internal fun hasPendingEntitySnapshots(): Boolean = entities.hasPendingSnapshots()

    /**
     * The page shows [urlPath] again without asking: an answer still on its way for another path is dropped, and
     * whether the user may still open it is checked again ([HaBootstrapMetadata.claimDashboard]).
     */
    fun claimDashboard(urlPath: String?) = metadata.claimDashboard(urlPath)

    /** The page put the config it got on screen: nothing skipped is owed any more. */
    fun dashboardShown() = metadata.dashboardShown()

    /** The page left the dashboards for the fallback; the next [fetchDashboard] or [claimDashboard] takes them back. */
    fun releaseDashboard() = metadata.releaseDashboard()

    /** Loads a different Lovelace dashboard config over the live socket ([HaBootstrapMetadata.fetchDashboard]); none while [DefaultPanel.WAITING]. */
    fun fetchDashboard(urlPath: String?) = if (urlPath == DefaultPanel.WAITING) metadata.releaseDashboard() else metadata.fetchDashboard(urlPath)

    /**
     * Calls a Home Assistant service (e.g., `light.toggle`, `climate.set_temperature`). A call HA turns down, or one
     * that never reaches it, is told as HA's `hass.callService` tells it ([ServiceCallFailure]): the listener's
     * [Listener.onServiceCallFailed] gets the toast's text.
     */
    fun callService(
        domain: String, service: String, serviceData: JSONObject? = null, target: JSONObject? = null,
        done: ((Boolean) -> Unit)? = null,
    ) = callServiceWithOutcome(domain, service, serviceData, target) { done?.invoke(it == ServiceCallOutcome.ACCEPTED) }

    internal fun callServiceWithOutcome(
        domain: String, service: String, serviceData: JSONObject?, target: JSONObject?, done: (ServiceCallOutcome) -> Unit,
    ) = callServiceWithError(domain, service, serviceData, target) { outcome, _ -> done(outcome) }

    /** [callServiceWithOutcome] with HA's error object beside a refusal, for a dialog that shows it in place. */
    internal fun callServiceWithError(
        domain: String, service: String, serviceData: JSONObject?, target: JSONObject?, expectedGen: Int? = null,
        done: (ServiceCallOutcome, JSONObject?) -> Unit,
    ) {
        val msg = JSONObject().put("type", "call_service").put("domain", domain).put("service", service)
        if (serviceData != null) msg.put("service_data", serviceData)
        if (target != null) msg.put("target", target)
        fun answered(res: JSONObject) {
            val error = res.optJSONObject("error")
            val lost = error == null || isTransportError(res)
            // HA counts a restart or core update that takes the connection with it as successful.
            if (res.optBoolean("success", false) || (lost && ServiceCallFailure.willDisconnect(domain, service, serviceData))) {
                done(ServiceCallOutcome.ACCEPTED, null)
                return
            }
            done(if (lost) ServiceCallOutcome.UNKNOWN else ServiceCallOutcome.REFUSED, error.takeIf { !lost })
            if (!closed.get()) reportServiceFailure(domain, service, if (lost) null else error)
        }
        // Not queued (no connection): the caller hears it now, so an optimistic write rolls back.
        if (transport.request(msg, expectedGen = expectedGen) { res -> answered(res) } <= 0) answered(JSONObject().put("success", false))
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

    private val history = HistoryReads(transport)

    /**
     * Fetches numeric history points for [entityIds] over the last [hoursToShow] hours, once ([HistoryReads]). It asks up to a
     * minute from now: a panel whose clock is behind Home Assistant's still gets the newest change.
     */
    fun fetchHistory(entityIds: List<String>, hoursToShow: Int = 24, onPoints: (Map<String, List<HistoryPoint>>) -> Unit) {
        val nowMs = VitroClock.now()
        history.fetch(entityIds, nowMs - hoursToShow.coerceAtLeast(1) * 3_600_000L, nowMs + 60_000L, onPoints)
    }

    /** [fetchHistory] for the [hours] before [endMs]: a graph whose window ends with the day or the hour. */
    fun fetchHistoryUntil(entityIds: List<String>, hours: Int, endMs: Long, onPoints: (Map<String, List<HistoryPoint>>) -> Unit) =
        history.fetch(entityIds, endMs - hours.coerceAtLeast(1) * 3_600_000L, endMs, onPoints)

    /** [fetchHistory], or [fetchHistoryUntil] with an [endMs], of one entity whose states [value] reads ([HistoryReads.fetchStates]). */
    fun fetchStateHistory(entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, onPoints: (List<HistoryPoint>) -> Unit) {
        val end = endMs ?: VitroClock.now()
        history.fetchStates(entityId, end - hours.coerceAtLeast(1) * 3_600_000L, endMs ?: (end + 60_000L), value, onPoints)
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
            if (ev.has("forecast")) {
                onForecast(ev.optJSONArray("forecast")?.let(ForecastDay::parseList).orEmpty())
            }
        }, {})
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
     * sent on; -1 while it waits for one, or for Home Assistant to load what it [needs] ([heldFailed]). Guarded by the object's own lock.
     */
    private class Held(
        val message: () -> JSONObject,
        val onEvent: (JSONObject, Boolean) -> Unit,
        val onError: (JSONObject?) -> Unit,
    ) {
        /** Its monitor: one of the client's locks ([OrderedLock.CLIENT]), taken before the transport's queue lock. */
        val monitor = OrderedLock(OrderedLock.CLIENT, "held subscription")
        var wireId = -1
        var gen = -1
        var ended = false

        /** The entity it's about, whose state comes once its integration is set up, or its command's integration. */
        var needs = ""

        /** That entity's newest state when it was sent ([EntityStore.deliveredVersion]): an older connection's may still be there. */
        var seen = 0L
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
        h.monitor.locked {
            if (h.ended || closed.get() || !transport.isAuthenticated) return
            val gen = transport.generation
            if (h.wireId > 0 && h.gen == gen) return
            val msg = runCatching { h.message() }.getOrElse { return }
            val need = msg.optString("entity_id").ifEmpty { msg.optString("type").substringBefore('/') }
            val seen = store.deliveredVersion(need)
            val first = AtomicBoolean(true)
            // Sent only on connection [gen], checked under the lock a dropped connection takes to end (expectedGen):
            // [h] is on the connection it names, or on none.
            val id = transport.subscribeWithId(msg, onError = { err -> heldFailed(h, err) }, expectedGen = gen) { _, ev ->
                h.onEvent(ev, first.getAndSet(false))
            }
            if (id > 0) {
                // Refused again on this connection, it waits until Home Assistant runs.
                h.needs = if (h.gen == gen) "" else need
                h.seen = seen
                h.wireId = id
                h.gen = gen
            }
        }
    }

    /**
     * Home Assistant turned [h] down: it ends, and its owner hears it once. A lost connection only sends it again. So does
     * one refused as [NOT_THERE_YET] while Home Assistant starts: its integration may not be loaded yet, or its entity not set
     * up. It goes out again once what it [Held.needs] is there ([resendWaiting]), and at the latest when Home Assistant runs.
     */
    private fun heldFailed(h: Held, error: JSONObject?) {
        val code = error?.optString("code")
        if (code in setOf(DISCONNECTED, SEND_FAILED)) return
        h.monitor.locked {
            if (h.ended) return
            if (code in NOT_THERE_YET && core.starting) {
                h.wireId = -1
                return
            }
            h.ended = true
        }
        held -= h
        h.onError(error)
    }

    private fun endHeld(h: Held) {
        val wire = h.monitor.locked {
            h.ended = true
            h.wireId.takeIf { it > 0 && h.gen == transport.generation }
        }
        held -= h
        wire?.let(transport::unsubscribe)
    }

    /** While Home Assistant starts: the held subscriptions it didn't know whose need is [there] since they were sent go out again. */
    private fun resendWaiting(there: (Held) -> Boolean) {
        if (!core.starting) return
        for (h in ArrayList(held)) if (h.monitor.locked { h.wireId < 0 && h.needs.isNotEmpty() && there(h) }) sendHeld(h)
    }

    /** A new connection, or Home Assistant runs: every held subscription that isn't on the connection goes out on it. */
    private fun resendHeld() {
        // Copied through toArray, not toList(): a card may stop its subscription on another thread meanwhile, and toList()
        // of a one-element set throws when that element goes between its size and next() (#1132).
        for (h in ArrayList(held)) sendHeld(h)
    }

    /** How many held subscriptions are live (tests). */
    internal fun heldCount(): Int = held.size

    /** How many requests wait for their result (tests). */
    internal fun pendingCount(): Int = transport.pendingCount()

    /**
     * HA's registries as its frontend hands them to cards ([HassRegistries]), for web islands: [onChange] gets the whole
     * set on the socket's thread, now when one is known and on every change; the returned handle stops it
     * ([HaBootstrapMetadata.watchRegistries]).
     */
    fun watchRegistries(onChange: (JSONObject) -> Unit): () -> Unit = metadata.watchRegistries(onChange)

    /** Subscribes to HA's server-side Jinja2 `render_template` (for markdown & mushroom-template-card). */
    fun subscribeTemplate(template: String, onRendered: (String) -> Unit): () -> Unit =
        subscribeTemplate(template, onRendered) {}

    /** Like [subscribeTemplate], calling [onError] once if Home Assistant refuses the template. */
    internal fun subscribeTemplate(
        template: String,
        onRendered: (String) -> Unit,
        onError: (JSONObject?) -> Unit,
    ): () -> Unit {
        val msg = JSONObject()
            .put("type", "render_template")
            .put("template", template)
        // Held across connections: a template a card shows keeps following HA after a reconnect.
        return hold({ JSONObject(msg.toString()) }, { ev, _ ->
            val rendered = ev.opt("result")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
            onRendered(rendered)
        }, onError)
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
     * bumped, before the requests it left waiting fail): its entity subscriptions go ([HaEntitySync.connectionLost]),
     * under the registry lock ([HaBootstrapMetadata.registryLock]) as when this was one step with the bump. An entity
     * subscription's failure callback, which runs after, finds none, as before. Ignored for any generation but the one
     * that just ended (only the reader calls it, so it always is).
     */
    private fun generationEnded(gen: Int) {
        if (gen != transport.generation - 1) return
        metadata.registryLock.locked { entities.connectionLost() }
    }

    /**
     * The end of connection [gen] (on the reader thread, after its requests failed with `disconnected`, no transport
     * lock held, before the next connection can authenticate): what this client counted for it goes
     * ([HaBootstrapMetadata.connectionEnded], under its registry lock). Ignored for any generation but the one that just
     * ended, as [generationEnded].
     */
    private fun connectionEnded(gen: Int) {
        if (gen != transport.generation - 1) return
        metadata.connectionEnded()
    }

    /**
     * Asks the token provider for the token now ([force]: a refreshed one), for the consumers its provider tells
     * (the engine's images, island proxy and islands). [done] gets it, or null. Any thread; doesn't block.
     */
    fun refreshToken(force: Boolean, done: (String?) -> Unit) = transport.refreshToken(force) { t -> done((t as? HaToken.Ok)?.token) }

    /**
     * `auth_ok` came: this connection's startup requests, in the order HA's frontend sends them (the tests script the
     * wire order exactly). What HA tells once per connection is [metadata]'s, the entity subscription [entities]'.
     */
    private fun onAuthenticated() {
        // 0. to 4. The user's language and HA's strings, HA's config, themes, the dashboard list, the Lovelace
        // resources, and the requested dashboard's config (and live lovelace_updated notifications).
        metadata.onAuthenticatedBeforeEntities()
        // 5. The entity subscription, once a view has picked its entities (on a reconnect, the last view's).
        entities.connectionAuthenticated()
        // 6. to 8. The signed-in user, their theme and panels; the display registries; the islands' registries.
        metadata.onAuthenticatedAfterEntities()
        // 9. The cards' own subscriptions (templates, forecasts, to-do lists, history streams): the ones the last
        // connection carried, and the ones asked for while it was down.
        resendHeld()
    }

    companion object {
        /** Error codes this client makes up when the connection fails (HA never sent them). */
        const val DISCONNECTED = "disconnected"

        /** What a command is refused with before its integration is loaded, and then before its entity is set up (forecasts, to-do lists). */
        private val NOT_THERE_YET = setOf("unknown_command", "invalid_entity_id")

        /** `lovelace/config`'s answer for a dashboard with no saved config: HA's frontend generates one. */
        const val CONFIG_NOT_FOUND = "config_not_found"

        /** The waits between the retries of a `lovelace/config` that failed with another error (about 30 s in all). */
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

        /** Default bound on the greeting and auth exchange; after `auth_ok`, the transport's keep-alive checks the connection. */
        const val AUTH_TIMEOUT_MS = 20_000L

        /**
         * How long a handshake waits for the panel's token: above the longest its token request may take (the core's
         * 10 s connect and 10 s read, behind one request already on its way). A shorter wait took a slow refresh for a
         * failed sign-in, and the page waited for a sign-in that never came.
         */
        const val TOKEN_WAIT_MS = 45_000L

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
    }
}
