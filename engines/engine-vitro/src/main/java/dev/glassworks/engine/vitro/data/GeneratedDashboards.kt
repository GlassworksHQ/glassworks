/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.ClimatePanel
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.LightPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.MaintenancePanel
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.model.SecurityPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.theme.HaRootVars
import org.json.JSONArray
import org.json.JSONObject

/**
 * The dashboards HA's frontend makes up itself, made here instead so Vitro draws them natively:
 *
 * - **No saved config** (`lovelace/config` answers `config_not_found`): HA's frontend shows one sections view headed
 *   "New section" ([OriginalStatesStrategy.defaultConfig]). Except the default dashboard when HA has no dashboard
 *   called `lovelace`: HA's frontend sends that to its Home panel (`/home`), generated below.
 * - **`strategy: {type: original-states}`**, on the dashboard or a view: HA's old auto-generated Overview, generated
 *   from every entity's state and the registries as HA's frontend does ([OriginalStatesStrategy]). It's generated
 *   again whenever a registry changes, as HA's view does (`checkStrategyShouldRegenerate`: the entity, device, area and
 *   floor registries). A state change alone doesn't, in HA either.
 * - **HA's Home panel** (`/home`, [HomeDashboardStrategy]): its `home` strategy lists the panel's views from the area
 *   registry, Home Assistant's state (starting, recovery mode) and the panel's `home` and `security` system data, read
 *   at each generation as `ha-panel-home` reads them at its setup. It's generated again when the areas change, when Home
 *   Assistant's config does (`core_config_updated`: it has started, [configChanged]) and when the `security` system
 *   data does, as the panel does; a generation that makes the same dashboard again delivers nothing.
 * - **Home summary panels** ([StrategyPanels]): each generates one view from the states, registries and panels.
 *   Registry, config and panel changes trigger regeneration. A state change alone updates the cards in place.
 *
 * What it reads, it reads as HA's frontend does: `get_states` for `hass.states` (in Home Assistant's order), the four
 * registry lists, `frontend/get_translations` for the `title` category (`loadBackendTranslation("title")`), and
 * `energy/get_prefs` when the energy integration is loaded. One generation runs at a time; a change while it runs
 * starts another once it's done. Answers come on the socket's thread.
 */
internal class GeneratedDashboards(
    private val transport: HaWsTransport,
    /** The registry feed ([HaBootstrapMetadata.watchRegistries]): it calls back on every change. */
    private val watchRegistries: ((JSONObject) -> Unit) -> (() -> Unit),
    private val haConfig: () -> JSONObject,
    private val currentUser: () -> JSONObject,
    /**
     * `hass.panels`' url paths to their `component_name`, null while HA hasn't listed them (the Home overview's summaries
     * read them; the summary panels are drawn only where they're listed).
     */
    private val panels: () -> Map<String, String>? = { null },
    /** Whether this connection's `get_panels` has answered: until then [panels] says nothing (null is no list yet). */
    private val panelsKnown: () -> Boolean = { true },
) {
    /** The registries the feed gave last ([watchRegistries]): the Home overview reads the entities and devices from them. */
    @Volatile private var registries: JSONObject? = null

    private val lock = OrderedLock(OrderedLock.LEAF, "GeneratedDashboards", leaf = true)

    /** Bumped by every [start] and [stop]: a generation for an older one delivers nothing. */
    private var epoch = 0
    private var unwatch: (() -> Unit)? = null

    /**
     * The newest dashboard fetch ([own]): only its answer may [start] or [stop] the generation. An older answer, decided
     * before the page asked for another dashboard, would otherwise end the newer one's generation (HA's Home panel's
     * answer comes on the timer, the others' on the socket's reader).
     */
    private var owner = 0

    /** The url path the generation is for, its generation's run, and whether a result went undelivered since. */
    private var livePath: String? = null
    private var liveRun: (() -> Unit)? = null
    private var dropped = false

    /** The url paths generated on this client: one claimed again from the page's cache isn't always live any more. */
    private val generatedPaths = HashSet<String?>()

    /** Dashboard fetch [fetch] is the page's now ([HaBootstrapMetadata.fetchDashboard], under its path lock). */
    fun own(fetch: Int) = lock.locked { owner = maxOf(owner, fetch) }

    /** Outcome of [reclaim]: nothing to do, caller must refetch, or run the returned regeneration outside caller locks. */
    sealed class Reclaim {
        object None : Reclaim()
        object Refetch : Reclaim()
        class Rerun(val run: () -> Unit) : Reclaim()
    }

    /**
     * The page shows [urlPath] again from its cache (`claimDashboard`), without fetching it. [Reclaim.Refetch] when it
     * must be fetched all the same: it was generated, and its generation has stopped for another's since. A live one
     * whose result the page missed while away returns [Reclaim.Rerun] so the caller invokes it after releasing its locks.
     */
    fun reclaim(urlPath: String?): Reclaim = lock.locked {
        if (urlPath !in generatedPaths) return Reclaim.None
        if (livePath != urlPath || liveRun == null) return Reclaim.Refetch
        if (!dropped) return Reclaim.None
        dropped = false
        Reclaim.Rerun(liveRun!!)
    }
    private var running = false
    private var again = false

    /**
     * HA's page has loaded the `title` translations ([OriginalStatesStrategy.Inputs.titlesInHass]): once one generation
     * has, on this client's connections (HA's page keeps them for its life, a reconnect too).
     */
    @Volatile private var titlesLoaded = false

    /** The Home panel's dashboard this [start] delivered last, as JSON text: the same one again isn't delivered. */
    private var delivered: String? = null
    private var energy: HomeEnergy? = null

    // The deadline and the socket can finish Home on different threads. The first one drains
    // the queue, including anything that arrives while it parses or calls the listener.
    private val homeAnswers = java.util.ArrayDeque<() -> Unit>()

    private fun inHomeOrder(answer: () -> Unit) {
        lock.locked {
            homeAnswers.addLast(answer)
            if (homeAnswers.size > 1) return
        }
        var next = answer
        while (true) {
            HaWsTransport.contained("home.delivery", next)
            next = lock.locked {
                homeAnswers.removeFirst()
                homeAnswers.peekFirst() ?: return
            }
        }
    }

    /** The Home panel's generation while one runs ([configChanged] starts it again), else null. */
    @Volatile private var onConfigChange: (() -> Unit)? = null

    /** The area registry's list as Home Assistant last gave it: a read that fails keeps it ([readHome]). */
    @Volatile private var lastAreas: JSONArray? = null

    /** Tests: runs between [panelListed]'s finding the panels unanswered and its waiting for them. */
    @Volatile internal var betweenPanelsCheck: (() -> Unit)? = null

    /** Tests: runs as [start] begins, before it decides whether its fetch still owns the generation. */
    @Volatile internal var beforeStart: (() -> Unit)? = null

    /** Tests can pause a Home delivery after the comparison, before the listener sees the parsed config. */
    @Volatile internal var beforeHomeDelivery: (() -> Unit)? = null

    /**
     * The Home overview's alert entities' subscription (`subscribe_entities`), its ids, what it knows of them, and whether
     * its first answer (every followed state) has come.
     */
    private var alertSub = -1
    private var alertIds: List<String> = emptyList()
    private var alertsGenerated: HomeOverviewRead.Alerts? = null
    private val alertStates = HashMap<String, Any?>()
    private var alertsKnown = false

    /**
     * The Home panel's `security` system data as last read or sent (`ha-panel-home`'s `_securityConfig`), in [canonical]
     * form: an event that brings the same is no change (HA's `deepEqual`). [UNREAD] until this start's first read.
     */
    private var securitySeen: Any? = UNREAD
    private var securityValue: JSONObject? = null

    /** The connection dropped: transport cleared its subscriptions, so followed alert states are no longer live. */
    fun connectionEnded() {
        val detach = lock.locked {
            alertSub = -1
            alertIds = emptyList()
            alertStates.clear()
            alertsKnown = false
            // The old Home watcher would hear the next connection's registries before its
            // dashboard is ready. The next Home start installs its own watcher.
            if (livePath != HomeDashboardStrategy.PANEL) return
            // A read started after the generation bump still reports an unqueued request.
            energy?.takeUnless { it.connection == transport.generation }?.cancel()
            running = false
            again = false
            liveRun = null
            unwatch.also { unwatch = null }
        }
        detach?.invoke()
    }

    /**
     * The config ([canonical]), panels, HA's strings ([HaText.version]) and the sensor classes' words the panel's last
     * generation read: [configChanged] with the same is none.
     */
    private var homeRead: Any? = null

    /** A summary panel's generation waits for this connection's panels ([readPanel]): their answer ([configChanged]) runs it. */
    private var awaitingPanels = false

    private fun readNow(config: JSONObject, panelsNow: Map<String, String>?) =
        listOf(canonical(config), panelsNow, HaText.version, SENSOR_NAMES.map { HaDisplay.deviceClassName("sensor", it) })

    /** The generation run the alert entities' changes start again: the one that followed them, never a later start's. */
    private var alertRun: (() -> Unit)? = null

    /**
     * Follows the states of the alert entities the Home overview was generated with ([alerts]; null: none), as HA's
     * `shouldRegenerate` does: when an entity's resolved severity changes (its state appears or goes, or its device
     * class changes), the overview is generated again. A smoke sensor whose state comes after the overview was made
     * thus brings its red alerts summary, without waiting for a registry change.
     */
    private fun followAlerts(mine: Int?, alerts: HomeOverviewRead.Alerts?) {
        val ids = alerts?.ids.orEmpty().filter(HaDashboardClient::isValidEntityId)
        var stale: (() -> Unit)? = null
        val (old, subscribe) = lock.locked {
            // [mine]: the generation's start. One that ends after the page left for another dashboard follows nothing:
            // its subscription would outlive it, and its changes would start the other dashboard's generation.
            if (mine != null && mine != epoch) return
            alertsGenerated = alerts
            alertRun = if (mine != null) liveRun else null
            if (ids == alertIds) {
                // The same entities: the states followed are newer than this generation's read. One that changed while it
                // was made (and not against the last generation) makes it again; before the first answer, that answer checks.
                if (alerts != null && alertsKnown && followedSeverities(alerts) != alerts.severities) stale = alertRun
                -1 to false
            } else {
                alertIds = ids
                alertStates.clear()
                alertsKnown = false
                (alertSub.also { alertSub = -1 }) to ids.isNotEmpty()
            }
        }
        stale?.invoke()
        if (old >= 0) transport.unsubscribe(old)
        if (!subscribe) return
        val msg = JSONObject().put("type", "subscribe_entities").put("entity_ids", JSONArray().also { a -> ids.forEach { a.put(it) } })
        val id = transport.subscribe(msg) { ev -> alertEvent(ids, ev) }
        // This follow's own list, not an equal one: a later generation's equal list may have replaced it meanwhile.
        val keep = lock.locked { if (alertIds === ids) { alertSub = id; true } else false }
        if (!keep && id >= 0) transport.unsubscribe(id)
    }

    /** One `subscribe_entities` event for the alert entities [ids]: their presence and device class, and a regeneration when a severity moved. */
    private fun alertEvent(ids: List<String>, ev: JSONObject) {
        val run = lock.locked {
            if (alertIds !== ids) return
            alertsKnown = true
            ev.optJSONObject("a")?.let { a -> for (k in a.keys()) alertStates[k] = a.optJSONObject(k)?.optJSONObject("a")?.opt("device_class") }
            ev.optJSONObject("c")?.let { c ->
                for (k in c.keys()) {
                    val change = c.optJSONObject(k) ?: continue
                    change.optJSONObject("+")?.optJSONObject("a")?.takeIf { it.has("device_class") }?.let { alertStates[k] = it.opt("device_class") }
                    if (change.optJSONObject("-")?.optJSONArray("a")?.let { r -> (0 until r.length()).any { r.optString(it) == "device_class" } } == true) alertStates[k] = null
                }
            }
            ev.optJSONArray("r")?.let { r -> for (i in 0 until r.length()) alertStates.remove(r.optString(i)) }
            val generated = alertsGenerated ?: return
            if (followedSeverities(generated) == generated.severities) return
            alertRun
        }
        run?.invoke()
    }

    /** The severities [alerts]' entities resolve to in the states followed ([alertStates]); under [lock]. */
    private fun followedSeverities(alerts: HomeOverviewRead.Alerts) =
        HomeOverviewStrategy.alertSeverities(alerts.strategy, { it in alertStates }, { alertStates[it]?.takeUnless { v -> v == JSONObject.NULL } })

    /**
     * Whether [value], the `security` system data read or sent for generation [mine], differs from what the panel has
     * ([securitySeen]); it's what the panel has from now on. `value || {}`, as HA's panel takes it.
     */
    private fun securityChanged(mine: Int, value: Any?): Boolean {
        val effective = value.takeUnless { it == null || it == JSONObject.NULL || it == false || it == "" || it == 0 } ?: JSONObject()
        val now = canonical(effective)
        val asObj = effective as? JSONObject
        return lock.locked {
            when {
                epoch != mine -> false
                // Before the first read settles: record the event's value; a successful read brings this value or
                // newer, and a failed read falls back to [securityValue] directly via [securityReadFailed].
                securitySeen === UNREAD -> { securitySeen = now; securityValue = asObj; false }
                now == securitySeen -> false
                else -> { securitySeen = now; securityValue = asObj; true }
            }
        }
    }

    /**
     * A non-transport failure reading `security` system data (connection still up): record `{}` when [UNREAD] (matching
     * HA's `_loadConfig` setting `_securityConfig = {}` on failure so a subsequent event with alerts triggers
     * regeneration), and return the recorded value (`securityValue ?: {}`) for this generation to use.
     */
    private fun securityReadFailed(mine: Int): JSONObject = lock.locked {
        if (epoch == mine && securitySeen === UNREAD) {
            securitySeen = canonical(JSONObject())
            securityValue = JSONObject()
        }
        if (epoch == mine) securityValue ?: JSONObject() else JSONObject()
    }

    /** [v] compared by content: objects as maps (no key order), lists as lists, numbers by value. */
    private fun canonical(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().toList().associateWith { canonical(v.opt(it)) }
        is JSONArray -> (0 until v.length()).map { canonical(v.opt(it)) }
        JSONObject.NULL -> null
        is Number -> v.toDouble()
        else -> v
    }

    /**
     * Home Assistant's config, its panels or HA's strings changed (`core_config_updated`, `get_panels`, a language's
     * strings installed, the integrations' words arriving): the panel is generated again, as
     * HA's regenerates on `hass.localize` too.
     */
    fun configChanged() {
        // The same config, panels and strings the panel was generated with (the first answers on a connection, a
        // `panels_updated` that changed nothing for this user) aren't a change: HA's panel doesn't generate again then.
        val now = readNow(haConfig(), panels())
        // Before the first read, nothing was generated yet: the generation on its way reads them as they are. Unless
        // it waited for the panels: their answer runs it, the same panels or not.
        val run = lock.locked {
            val waited = awaitingPanels && panelsKnown()
            if (waited) awaitingPanels = false
            waited || homeRead != null && now != homeRead
        }
        if (run) onConfigChange?.invoke()
    }

    /**
     * Generates [raw] (a config [generates]) for [urlPath] now and on every registry change, until [stop] or the next
     * [start]. Each result goes to [deliver] while [stillShown] holds; a read Home Assistant refused goes to [fail] with
     * its error code, once.
     */
    fun start(
        fetch: Int,
        urlPath: String?,
        raw: JSONObject,
        stillShown: () -> Boolean,
        deliver: (dev.glassworks.engine.vitro.model.DashboardConfig) -> Unit,
        fail: (String) -> Unit,
    ) {
        beforeStart?.invoke()
        var old: (() -> Unit)? = null
        lateinit var run: () -> Unit
        // Whether this answer still owns the generation, and the swap to it, are one step: a newer fetch's start can't
        // land between them and be cancelled by this one.
        val mine = lock.locked {
            if (fetch != owner) return
            epoch++
            energy?.cancel()
            energy = null
            running = false
            again = false
            delivered = null
            dropped = false
            old = unwatch.also { unwatch = null }
            val e = epoch
            run = { generate(e, urlPath, raw, stillShown, deliver, fail) }
            livePath = urlPath
            liveRun = run
            securitySeen = UNREAD
            securityValue = null
            homeRead = null
            awaitingPanels = false
            generatedPaths += urlPath
            // Home and its summary panels also follow Home Assistant's config and panels (its start:
            // [configChanged]); the Home panel its `security` system data too.
            onConfigChange = if (HomeDashboardStrategy.uses(raw) || StrategyPanels.of(raw, urlPath) != null) run else null
            e
        }
        old?.invoke()
        val home = HomeDashboardStrategy.uses(raw)
        // The feed calls back at once when it has the registries, and again on every change: each is a generation.
        val feed = watchRegistries { reg -> registries = reg; run() }
        val sub = if (!home) -1 else transport.subscribe(JSONObject().put("type", "frontend/subscribe_system_data").put("key", "security")) { ev -> if (securityChanged(mine, ev.opt("value"))) run() }
        val handle = { if (onConfigChange === run) onConfigChange = null; feed(); if (sub >= 0) transport.unsubscribe(sub); followAlerts(null, null) }
        val keep = lock.locked { if (epoch == mine) { unwatch = handle; true } else false }
        if (!keep) handle()
    }

    /**
     * Stops regenerating (another dashboard, a config without the strategy, or the page left the dashboards). True when
     * a dashboard was being generated: one the page comes back to must be fetched and generated again.
     */
    fun stop(fetch: Int): Boolean {
        val handle = lock.locked {
            // An older fetch's answer, or the page's release before its newest fetch: the newer generation stays.
            if (fetch != owner) return false
            epoch++
            energy?.cancel()
            energy = null
            running = false
            again = false
            livePath = null
            liveRun = null
            unwatch.also { unwatch = null }
        }
        handle?.invoke()
        return handle != null
    }

    private fun generate(
        mine: Int,
        urlPath: String?,
        raw: JSONObject,
        stillShown: () -> Boolean,
        deliver: (dev.glassworks.engine.vitro.model.DashboardConfig) -> Unit,
        fail: (String) -> Unit,
    ) {
        val panel = StrategyPanels.of(raw, urlPath)
        val overview = panel == null && HomeDashboardStrategy.uses(raw)
        val read = lock.locked {
            if (epoch != mine) return
            if (running) { again = true; return }
            running = true
            energy?.cancel()
            energy = if (overview) HomeEnergy(transport.generation) else null
            energy
        }
        // The panels deliver only a dashboard that changed: their generations follow more than the registries.
        val home = overview || panel != null
        fun finish(config: JSONObject?, error: String?) {
            val text = if (home) config?.toString() else null
            var same = false
            val rerun = lock.locked {
                if (epoch != mine || read?.active == false) return
                running = false
                same = text != null && text == delivered
                again.also { again = false }
            }
            when {
                error != null -> if (stillShown()) fail(error)
                config != null && !same && !stillShown() -> lock.locked { if (epoch == mine) dropped = true }
                config != null && !same -> {
                    // Only a dashboard that went out counts as delivered: one the page didn't take doesn't hold the next back.
                    if (home) lock.locked {
                        if (epoch != mine || read?.active == false) return
                        delivered = text
                    }
                    if (read != null) beforeHomeDelivery?.invoke()
                    deliver(LovelaceParser.parseDashboard(config, text))
                }
            }
            if (rerun && error == null) generate(mine, urlPath, raw, stillShown, deliver, fail)
        }
        when {
            panel != null -> readPanel(panel, mine, ::finish)
            read != null -> readHome(mine, raw, read) { config, error -> inHomeOrder { finish(config, error) } }
            else -> read { inputs, error -> finish(inputs?.let { OriginalStatesStrategy.expand(raw, it) }, error) }
        }
    }

    /**
     * The Home panel's dashboard: `ha-panel-home`'s `_loadConfig` (its `home` and `security` system data; one it can't
     * read is none, as HA's panel goes on without it), `hass.config` as the connection follows it ([HaCoreConfig]) and
     * `hass.areas`, then the `home` strategy. An area list Home Assistant didn't give is the last one it did; with none
     * yet, [done] gets the read's error code, and the panel goes to HA's frontend (Vitro's again on the next connection).
     */
    private fun readHome(mine: Int, raw: JSONObject, read: HomeEnergy, done: (JSONObject?, String?) -> Unit) {
        fun overview(config: JSONObject) = registries != null && config.optString("state") == "RUNNING" &&
            !config.optBoolean("recovery_mode", false)
        val initial = haConfig()
        val early = if (overview(initial)) HomeOverviewRead.overviewCommands() else emptyMap()
        if (early.isNotEmpty()) read.start(transport, initial)
        val commands = linkedMapOf(
            "home" to JSONObject().put("type", "frontend/get_system_data").put("key", "home"),
            "security" to JSONObject().put("type", "frontend/get_system_data").put("key", "security"),
            // `hass.areas` in the registry's order (the feed's keyed copy is only the trigger).
            "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
        )
        commands.putAll(early)
        val results = HashMap<String, JSONObject?>()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        val settle = settle@{ key: String, res: JSONObject? ->
            synchronized(results) { results[key] = if (key in early) res else res?.takeIf { it.optBoolean("success", false) } }
            if (key == "areas") res?.takeIf { it.optBoolean("success", false) }?.optJSONArray("result")?.let { lastAreas = it }
            if (key == "security") {
                val okResult = res?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
                if (okResult != null) {
                    securityChanged(mine, okResult.opt("value"))
                } else if (res != null && !HaDashboardClient.isTransportError(res)) {
                    val fallback = securityReadFailed(mine)
                    synchronized(results) { results["securityFallback"] = fallback }
                }
            }
            val areaError = if (key == "areas" && results["areas"] == null) res?.optJSONObject("error")?.optString("code", "").orEmpty() else null
            if (areaError != null) synchronized(results) { results["areaError"] = JSONObject().put("code", areaError.ifEmpty { "unknown_error" }) }
            if (left.decrementAndGet() == 0) {
                val config = haConfig()
                val panelsNow = panels()
                lock.locked { if (epoch == mine) homeRead = readNow(config, panelsNow) }
                val areas = lastAreas
                if (areas == null) return@settle done(null, results["areaError"]?.optString("code") ?: "unknown_error")
                val strategy = HomeDashboardStrategy.config(
                    results["home"]?.optJSONObject("result")?.optJSONObject("value"),
                    results["security"]?.optJSONObject("result")?.optJSONObject("value") ?: results["securityFallback"],
                ).getJSONObject("strategy")
                // The panel's own config ([raw]) names only the strategy: the system data's options are added here.
                raw.optJSONObject("strategy")?.let { own -> own.keys().forEach { k -> if (!strategy.has(k)) strategy.put(k, own.get(k)) } }
                val inputs = HomeDashboardStrategy.Inputs(
                    running = config.optString("state", "RUNNING") != "NOT_RUNNING",
                    recoveryMode = config.optBoolean("recovery_mode", false),
                    areas = HomeDashboardStrategy.areasOf(areas),
                    localize = { HaText.ui(it) },
                )
                // Its overview generated as HA's `hui-root` generates it ([HomeOverviewRead]).
                val known = HomeOverviewRead.Known(registries, areas, config, panelsNow?.keys.orEmpty(), currentUser().optBoolean("is_admin", false))
                val prefs = if (inputs.running && !inputs.recoveryMode && known.registries != null) read.start(transport, config) else null
                HomeOverviewRead.expand(transport, { HomeDashboardStrategy.generate(strategy, inputs) }, known,
                    results.filterKeys { it in early }, prefs) { d, alerts ->
                    if (read.active) {
                        followAlerts(mine, alerts)
                        done(d, null)
                    }
                }
            }
        }
        val sendFailed = JSONObject().put("success", false).put("error", JSONObject().put("code", HaDashboardClient.SEND_FAILED))
        for ((key, msg) in commands) if (transport.request(msg) { settle(key, it) } < 0) settle(key, sendFailed)
    }

    /**
     * [panel]'s dashboard: `hass.states` (`get_states`, in Home Assistant's order), the
     * entity and device registries (the feed's), the area and floor lists in their registries' order, and `hass.panels`.
     * A dropped connection, or registries the feed hasn't given yet, make nothing now ([done] with neither): the
     * reconnect or the feed's answer generates it. A read Home Assistant refused is its error, and so is a panel HA doesn't
     * list for this user ([StrategyPanels.unlisted]: `config_not_found`): HA's page answers the panel's URL then. A new
     * connection's panels not answered yet decide nothing: the panel keeps its view, and their answer generates it again.
     */
    private fun readPanel(panel: String, mine: Int, done: (JSONObject?, String?) -> Unit) {
        if (!panelListed(panel, mine, panels(), done)) return
        val reg = registries ?: return done(null, null)
        val commands = linkedMapOf(
            "states" to JSONObject().put("type", "get_states"),
            "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
            "floors" to JSONObject().put("type", HassRegistries.Kind.FLOORS.command),
        )
        // The Security panel's `_loadConfig`: its `security` system data, the alerts and favorites its strategy shows.
        if (panel == SecurityPanel.PANEL) commands["security"] = JSONObject().put("type", "frontend/get_system_data").put("key", "security")
        val results = HashMap<String, JSONObject?>()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        val settle = settle@{ key: String, res: JSONObject? ->
            synchronized(results) { results[key] = res }
            if (left.decrementAndGet() == 0) {
                val all = synchronized(results) { HashMap(results) }
                val panelsNow = panels()
                // Checked again as the reads end: the panels may have gone, or be a new connection's not answered yet.
                if (!panelListed(panel, mine, panelsNow, done)) return@settle
                lock.locked { if (epoch == mine) homeRead = readNow(haConfig(), panelsNow) }
                fun ok(r: JSONObject?) = r?.optBoolean("success", false) == true
                fun noFloors(r: JSONObject?) = r === all["floors"] && r?.optJSONObject("error")?.optString("code") == "unknown_command"
                fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
                // An older Home Assistant without floors answers `unknown_command`: no floors, as `hass.floors` is then.
                // Any other refusal is HA's to answer: a view without the floors would drop their devices.
                val refused = listOf(all["states"], all["areas"], all["floors"]).firstOrNull { !ok(it) && !noFloors(it) }
                when {
                    all.values.any { it == null || HaDashboardClient.isTransportError(it) } -> done(null, null)
                    refused != null -> done(null, refused.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" })
                    else -> {
                        val states = all.getValue("states")!!.optJSONArray("result")
                        // `hass.states`: each state's attributes by its id, in Home Assistant's order.
                        val attributes = LinkedHashMap<String, JSONObject>()
                        for (i in 0 until (states?.length() ?: 0)) {
                            val st = states!!.optJSONObject(i) ?: continue
                            val id = st.optString("entity_id").ifEmpty { null } ?: continue
                            attributes[id] = st.optJSONObject("attributes") ?: JSONObject()
                        }
                        val ids = attributes.keys.toList()
                        val registries = HomeEntityFilters.Registries.of(
                            reg.optJSONObject(HassRegistries.Kind.ENTITIES.key),
                            reg.optJSONObject(HassRegistries.Kind.DEVICES.key),
                            list(all.getValue("areas")!!.optJSONArray("result")),
                            list(all["floors"]?.takeIf { ok(it) }?.optJSONArray("result")),
                        )
                        val homePanel = panelsNow?.containsKey(HomeDashboardStrategy.PANEL) == true
                        val localize = { key: String, args: Map<String, String> -> panelText(key, args) }
                        // HA's header gives an admin a pencil once the panel's config is read (`is_admin && this._config`), which
                        // opens HA's own editor: Vitro has neither, so that page is HA's to draw.
                        if (panel == SecurityPanel.PANEL && ok(all["security"]) && currentUser().optBoolean("is_admin", false)) {
                            return@settle done(null, SecurityPanel.ADMIN_EDITS)
                        }
                        val made = when (panel) {
                            ClimatePanel.PANEL -> ClimatePanel.dashboard(ids, { attributes[it] }, registries, localize, homePanel)
                            MaintenancePanel.PANEL -> MaintenancePanel.dashboard(attributes, registries, localize, homePanel)
                            SecurityPanel.PANEL -> try {
                                // A refused read leaves HA without a config, so there are no alerts or favorites.
                                val data = all["security"]?.takeIf { ok(it) }?.optJSONObject("result")?.optJSONObject("value")
                                val components = haConfig().optJSONArray("components")
                                val logbook = components != null && (0 until components.length()).any { components.optString(it) == "logbook" }
                                SecurityPanel.dashboard(ids, { attributes[it] }, registries, localize, homePanel, SecurityPanel.Config.of(data), logbook)
                            } catch (_: IllegalArgumentException) {
                                // HA's strategy shows its error card for malformed system data.
                                return@settle done(null, "unknown_error")
                            }
                            else -> LightPanel.dashboard(ids, registries, localize, homePanel)
                        }
                        done(made, null)
                    }
                }
            }
        }
        for ((key, msg) in commands) if (transport.request(msg) { settle(key, it) } < 0) settle(key, null)
    }

    /**
     * `hass.localize` for the panels' strategies: HA's strings, and the integrations' words it has loaded (the Climate
     * panel names an area's sensors by `component.sensor.entity_component.<class>.name`).
     */
    private fun panelText(key: String, args: Map<String, String>): String =
        HaText.ui(key, args).ifEmpty {
            COMPONENT_NAME.matchEntire(key)?.let { m -> HaDisplay.deviceClassName(m.groupValues[1], m.groupValues[2]) }.orEmpty()
        }

    /**
     * Whether [panel] is HA's to have now ([panelsNow]); [done] is told otherwise. Panels not answered yet on
     * this connection decide nothing: nothing now, and their answer runs generation [mine] again ([configChanged]).
     */
    private fun panelListed(panel: String, mine: Int, panelsNow: Map<String, String>?, done: (JSONObject?, String?) -> Unit): Boolean {
        // The check and the wait are one step under [lock], which [configChanged] decides under too: the panels' answer,
        // set before its [configChanged], either is seen here or sees the wait there, never between.
        val known = lock.locked {
            panelsKnown().also { known -> if (!known) { betweenPanelsCheck?.invoke(); if (epoch == mine) awaitingPanels = true } }
        }
        if (!known) {
            done(null, null)
            return false
        }
        if (StrategyPanels.unlisted(panel, panelsNow)) {
            done(null, HaDashboardClient.CONFIG_NOT_FOUND)
            return false
        }
        return true
    }

    /**
     * Whether [raw], [urlPath]'s config, is one this generates: `original-states` ([OriginalStatesStrategy.uses]), the
     * Home panel's (only at its own path: a dashboard saved as `strategy: {type: home}` is a strategy dashboard), or the
     * summary panel's ([StrategyPanels.of], only at its path).
     */
    fun generates(raw: JSONObject, urlPath: String?): Boolean =
        OriginalStatesStrategy.uses(raw) || urlPath == HomeDashboardStrategy.PANEL && HomeDashboardStrategy.uses(raw) ||
            StrategyPanels.of(raw, urlPath) != null

    /** Reads what the strategy needs, then [done] with it, or with the code of the first read HA refused. */
    private fun read(done: (OriginalStatesStrategy.Inputs?, String?) -> Unit) {
        val config = haConfig()
        val energy = config.optJSONArray("components")?.let { c -> (0 until c.length()).any { c.optString(it) == "energy" } } == true
        val commands = linkedMapOf(
            "states" to JSONObject().put("type", "get_states"),
            "entities" to JSONObject().put("type", HassRegistries.Kind.ENTITIES.command),
            "devices" to JSONObject().put("type", HassRegistries.Kind.DEVICES.command),
            "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
            "titles" to JSONObject().put("type", "frontend/get_translations").put("language", HaLocale.current.language.ifEmpty { "en" }).put("category", "title"),
        )
        if (energy) commands["energy"] = JSONObject().put("type", "energy/get_prefs")
        val results = HashMap<String, JSONObject>()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        for ((key, msg) in commands) {
            val sent = transport.request(msg) { res ->
                synchronized(results) { results[key] = res }
                if (left.decrementAndGet() == 0) finish(results, done)
            }
            if (sent < 0) {
                synchronized(results) { results[key] = JSONObject().put("success", false).put("error", JSONObject().put("code", HaDashboardClient.SEND_FAILED)) }
                if (left.decrementAndGet() == 0) finish(results, done)
            }
        }
    }

    private fun finish(results: Map<String, JSONObject>, done: (OriginalStatesStrategy.Inputs?, String?) -> Unit) {
        // The energy card is left out when its preferences can't be read, as HA does; any other read must succeed.
        for (key in listOf("states", "entities", "devices", "areas")) {
            val res = results.getValue(key)
            if (!res.optBoolean("success", false)) {
                return done(null, res.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" })
            }
        }
        val titles = results["titles"]?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")?.optJSONObject("resources")
        val energy = results["energy"]?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
        val config = haConfig()
        val inputs = inputsOf(
            states = results.getValue("states").optJSONArray("result"),
            entities = results.getValue("entities").optJSONObject("result"),
            devices = results.getValue("devices").optJSONArray("result"),
            areas = results.getValue("areas").optJSONArray("result"),
            titles = titles,
            running = config.optString("state", "RUNNING") != "NOT_RUNNING",
            recoveryMode = config.optBoolean("recovery_mode", false),
            isAdmin = currentUser().optBoolean("is_admin", false),
            energyPrefs = energy,
            titlesInHass = titlesLoaded,
        )
        if (titles != null) titlesLoaded = true
        done(inputs, null)
    }

    companion object {
        /** [securitySeen] before the panel has read its `security` system data. */
        private val UNREAD = Any()

        /**
         * The strategy's inputs from Home Assistant's own answers: `get_states`, `list_for_display`'s compressed
         * entities, the device and area lists, and the `title` translations. Lists keep Home Assistant's order, which
         * HA's frontend keeps in its objects.
         */
        fun inputsOf(
            states: JSONArray?,
            entities: JSONObject?,
            devices: JSONArray?,
            areas: JSONArray?,
            titles: JSONObject?,
            running: Boolean = true,
            recoveryMode: Boolean = false,
            isAdmin: Boolean = false,
            energyPrefs: JSONObject? = null,
            /** HA's frontend strings ([HaText] on a panel; a test's own). */
            ui: (String, Map<String, String>) -> String = { key, args -> HaText.ui(key, *args.toList().toTypedArray()) },
            // HA's generator calls `stringCompare(a, b)` with no language: the browser's default, the panel's own.
            compare: Comparator<String> = HaStringCompare(),
            /** HA's default theme's (light and dark agree): a theme's own colors for these aren't followed. */
            cssVar: (String) -> String = { name -> HaRootVars.of(false)[name.removePrefix("--")].orEmpty() },
            titlesInHass: Boolean = true,
        ): OriginalStatesStrategy.Inputs {
            fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k, "").ifEmpty { null }
            val stateList = (0 until (states?.length() ?: 0)).mapNotNull { states!!.optJSONObject(it) }.mapNotNull { s ->
                val id = s.optString("entity_id").ifEmpty { return@mapNotNull null }
                OriginalStatesStrategy.State(id, s.optJSONObject("attributes") ?: JSONObject())
            }
            val categories = entities?.optJSONObject("entity_categories")
            val entityArr = entities?.optJSONArray("entities")
            val entityList = (0 until (entityArr?.length() ?: 0)).mapNotNull { entityArr!!.optJSONObject(it) }.mapNotNull { e ->
                val id = e.optString("ei").ifEmpty { return@mapNotNull null }
                OriginalStatesStrategy.Entity(
                    entityId = id,
                    deviceId = e.str("di"),
                    areaId = e.str("ai"),
                    entityCategory = if (e.has("ec") && !e.isNull("ec")) categories?.optString(e.get("ec").toString(), "")?.ifEmpty { null } else null,
                    platform = e.str("pl"),
                    hidden = e.optBoolean("hb", false),
                    name = e.str("en"),
                    nextNamePart = e.str("np"),
                )
            }
            val deviceList = (0 until (devices?.length() ?: 0)).mapNotNull { devices!!.optJSONObject(it) }.mapNotNull { d ->
                val id = d.optString("id").ifEmpty { return@mapNotNull null }
                OriginalStatesStrategy.Device(
                    id = id, name = d.str("name"), nameByUser = d.str("name_by_user"), areaId = d.str("area_id"),
                    entryType = d.str("entry_type"), parentDeviceId = d.str("parent_device_id"), nextNamePart = d.str("next_name_part"),
                )
            }
            val areaList = (0 until (areas?.length() ?: 0)).mapNotNull { areas!!.optJSONObject(it) }.mapNotNull { a ->
                val id = a.optString("area_id").ifEmpty { return@mapNotNull null }
                OriginalStatesStrategy.Area(id, a.optString("name", ""))
            }
            return OriginalStatesStrategy.Inputs(
                states = stateList,
                entities = entityList,
                devices = deviceList,
                areas = areaList,
                localize = { key, args ->
                    // `component.<domain>.title` from the backend's titles, every other key from HA's frontend strings.
                    titles?.optString(key, "")?.ifEmpty { null } ?: ui(key, args)
                },
                compare = compare,
                running = running,
                recoveryMode = recoveryMode,
                isAdmin = isAdmin,
                energyPrefs = energyPrefs,
                cssVar = cssVar,
                titlesInHass = titlesInHass,
            )
        }

        /**
         * Sends [msg], `lovelace/config` for [urlPath], with its answer to [answer]. Not for HA's Home panel or its summary
         * panels, which have no Lovelace config: their configs are their strategies ([HomeDashboardStrategy.config],
         * [StrategyPanels.config]), which [start] generates. Those are answered on the transport's timer, as HA's answer would
         * come, off the caller's locks.
         */
        fun requestConfig(transport: HaWsTransport, urlPath: String?, msg: JSONObject, answer: (JSONObject) -> Unit) {
            val own = when (urlPath) {
                HomeDashboardStrategy.PANEL -> HomeDashboardStrategy.config(null, null)
                in StrategyPanels.ALL -> StrategyPanels.config(urlPath!!)
                else -> null
            }
            if (own == null) transport.request(msg, onResult = answer)
            else transport.schedule(0) { answer(JSONObject().put("success", true).put("result", own)) }
        }

        /** The sensor classes the Climate panel names its areas' sensors by: their words arriving generate it again. */
        private val SENSOR_NAMES = listOf("temperature", "humidity")

        /** `component.<domain>.entity_component.<class>.name`: an integration's name for a device class. */
        private val COMPONENT_NAME = Regex("""component\.([^.]+)\.entity_component\.([^.]+)\.name""")

        /** The no-config dashboard HA's frontend shows ([OriginalStatesStrategy.defaultConfig]), in the user's language. */
        fun defaultConfig() = LovelaceParser.parseDashboard(OriginalStatesStrategy.defaultConfig { HaText.ui(it) })
    }
}
