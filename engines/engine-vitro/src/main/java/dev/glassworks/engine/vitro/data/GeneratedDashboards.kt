/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.model.RoomLights
import dev.glassworks.engine.vitro.model.SecurityPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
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
 * - **Home summary panels** ([StrategyPanels]): Energy uses its own preferences. The other panels generate one view from states and registries.
 *   Registry, config and panel changes trigger regeneration. A state change alone updates the cards in place.
 *
 * What it reads, it reads as HA's frontend does: `get_states` for `hass.states` (in Home Assistant's order), the four
 * registry lists, `frontend/get_translations` for the `title` category (`loadBackendTranslation("title")`), and
 * `energy/get_prefs` when the energy integration is loaded. One generation runs at a time; a change while it runs
 * starts another once it's done. Answers come on the socket's thread.
 */
internal class GeneratedDashboards(
    private val transport: HaWsTransport,
    private val shared: SharedSubscriptions,
    /** The registry feed ([HaBootstrapMetadata.watchRegistries]): it calls back on every change. */
    private val watchRegistries: ((JSONObject) -> Unit) -> (() -> Unit),
    private val panelRequests: PanelRequests,
    private val core: HaCoreConfig,
    private val access: () -> HomeAccess?,
    /**
     * `hass.panels`' url paths to their `component_name`, null while HA hasn't listed them (the Home overview's summaries
     * read them; the summary panels are drawn only where they're listed).
     */
    private val panels: () -> Map<String, String>?,
    /** Whether this connection's `get_panels` has answered: until then [panels] says nothing (null is no list yet). */
    private val panelsKnown: () -> Boolean,
    private val energyWords: EnergyWords,
    /** `home`'s system data, each time Home is made ([dev.glassworks.engine.vitro.ui.HomeWelcome]). */
    private val onHomeSettings: (JSONObject, HomeWelcomeRead.Answer?) -> Unit = { _, _ -> },
    /** Whether the welcome still needs to know the version the home was set up with: read with Home then. */
    private val homeVersionWanted: () -> Boolean = { false },
    private val onEnergyPrefs: (EnergyPrefs) -> Unit = {},
    private val registryRevision: () -> Long = { 0L },
    private val onConfirmed: (String?, String?, StrategyToken?) -> Unit = { _, _, _ -> },
) {
    /** The registries the feed gave last ([watchRegistries]): the Home overview reads the entities and devices from them. */
    @Volatile private var registries: JSONObject? = null

    private val lock = OrderedLock(OrderedLock.LEAF, "GeneratedDashboards", leaf = true)

    /** Bumped by every [start] and [stop]: a generation for an older one delivers nothing. */
    private var epoch = 0
    /** Null until this generation has the initial settings for each panel it uses. */
    private var settings: HomePanelSettings? = null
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
     * For a saved dashboard, what generates the one the page leaves stops, as that one's fetched config would stop it.
     */
    fun reclaim(urlPath: String?): Reclaim = lock.locked {
        if (urlPath !in generatedPaths) return if (liveRun == null) Reclaim.None else owner.let { left -> Reclaim.Rerun { stop(left) } }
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
    private val shownPanel = ShownStrategyPanel()
    private val securityWatch = SecurityWatch(transport, shared)
    private var liveOriginalStates = false
    private var energy: HomeEnergy? = null

    private val homeAnswers = AnswersInOrder("home.delivery")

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

    /** The `security` system data the Home or Security panel has; under [lock]. */
    private var security = HomeSecurityData()

    /** The confirmed user or role changed: drop cached area, registry and security copies from the previous user. */
    fun userChanged() = lock.locked {
        lastAreas = null; registries = null; security = HomeSecurityData(); delivered = null; homeRead = null
        shownPanel.clear()
    }

    /** The connection dropped: transport cleared its subscriptions, so followed alert states are no longer live. */
    fun connectionEnded() {
        val detach = lock.locked {
            alertSub = -1
            alertIds = emptyList()
            alertStates.clear()
            alertsKnown = false
            if (settings?.lights !== RoomLights.WholeArea) settings = null
            // The old Home or original-states watcher would hear the next connection's registries before its
            // dashboard and role are ready. The reconnect's refetch installs its own watcher.
            if (livePath in StrategyPanels.ALL) return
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

    private fun readNow(config: JSONObject, panelsNow: Map<String, String>?, originalStates: Boolean = false): Any =
        if (originalStates) HaText.version
        else listOf(canonical(config), panelsNow, HaText.version, SENSOR_NAMES.map { HaDisplay.deviceClassName("sensor", it) })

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

    /** Whether [value], the `security` system data read or sent for generation [mine], differs from what the panel has. */
    private fun securityChanged(mine: Int, value: Any?): Boolean = lock.locked { epoch == mine && security.changed(value) }

    /**
     * Home Assistant's config, its panels or HA's strings changed (`core_config_updated`, `get_panels`, a language's
     * strings installed, the integrations' words arriving): the panel is generated again, as
     * HA's regenerates on `hass.localize` too.
     */
    fun configChanged() {
        // The same config, panels and strings the panel was generated with (the first answers on a connection, a
        // `panels_updated` that changed nothing for this user) aren't a change: HA's panel doesn't generate again then.
        val (config, original) = lock.locked {
            val c = if (livePath == EnergyPanel.PANEL) core.answer ?: return else core.current
            c to liveOriginalStates
        }
        val now = readNow(config, panels(), original)
        // Before the first read, nothing was generated yet: the generation on its way reads them as they are. Unless
        // it waited for the panels: their answer runs it, the same panels or not.
        val run = lock.locked {
            val waited = shownPanel.takeWait(livePath, accessKnown(livePath), core.answer != null)
            // Starting and recovery need no overview inputs. Don't queue them behind an unfinished read.
            if (livePath == HomeDashboardStrategy.PANEL && HomeOverviewRead.statusOnly(config) && (running || now != homeRead)) {
                energy?.cancel()
                running = false
                again = false
                true
            } else waited || homeRead != null && now != homeRead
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
        haVersion: String,
        stillShown: () -> Boolean,
        deliver: (DashboardConfig) -> Unit,
        fail: (String) -> Unit,
    ) {
        beforeStart?.invoke()
        val home = HomeDashboardStrategy.uses(raw)
        val panel = StrategyPanels.of(raw, urlPath)
        val preferences = HomePanelSettings.Feed.of(if (home) HomeDashboardStrategy.PANEL else panel, haVersion)
        var old: (() -> Unit)? = null
        lateinit var run: () -> Unit
        // Whether this answer still owns the generation, and the swap to it, are one step: a newer fetch's start can't
        // land between them and be cancelled by this one.
        val mine = lock.locked {
            if (fetch != owner) return
            // Nor for a dashboard the page has left without a fetch, for one it still had: back on it, it's asked for again ([reclaim]).
            if (!stillShown()) {
                generatedPaths += urlPath
                return
            }
            epoch++
            energy?.cancel()
            energy = null
            old = unwatch.also { unwatch = null }
            running = false
            again = false
            delivered = null
            settings = preferences.ready
            shownPanel.starting(panel)
            dropped = false
            val e = epoch
            run = { generate(e, urlPath, raw, stillShown, deliver, fail) }
            livePath = urlPath
            liveRun = run
            liveOriginalStates = !home && panel == null
            security = HomeSecurityData()
            homeRead = null
            energyWords.restart()
            generatedPaths += urlPath
            // Home, its summary panels, and original-states follow [configChanged] (each reads only its own inputs).
            onConfigChange = run
            e
        }
        old?.invoke()
        // The feed calls back at once when it has the registries, and again on every change: each is a generation.
        val feed = watchRegistries { reg -> registries = reg; run() }
        val stopSecurity = if (!home) null else shared.subscribeOnConnection(
            transport.generation, JSONObject().put("type", "frontend/subscribe_system_data").put("key", "security"),
        ) { ev ->
            if (securityChanged(mine, ev.opt("value"))) run()
        }
        val stopSettings = preferences.subscribe(transport, shared) { key, event ->
            val changed = lock.locked {
                if (mine != epoch) return@locked false
                val next = preferences.update(key, event) ?: return@locked false
                if (settings == next) return@locked false
                settings = next
                true
            }
            if (changed) run()
        }
        val handle = {
            if (onConfigChange === run) onConfigChange = null
            feed()
            stopSecurity?.invoke()
            stopSettings()
            followAlerts(null, null)
            securityWatch.stop()
        }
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
            liveOriginalStates = false
            livePath = null
            settings = null
            liveRun = null
            shownPanel.stop()
            unwatch.also { unwatch = null }
        }
        handle?.invoke()
        return handle != null
    }

    /** Restores verified settings synchronously when a shelved panel returns before its async watcher restarts. */
    fun seedSettings(token: StrategyToken?) = lock.locked {
        if (token?.settings != null) settings = token.settings
    }

    /** Recheck a visible control against the latest event, even when the UI still has an older generation. */
    fun allowsRoomLights(ids: JSONArray): Boolean = lock.locked {
        val current = settings?.lights as? RoomLights.Listed ?: return false
        ids.length() > 0 && (0 until ids.length()).none { ids.optString(it) in current.hidden }
    }

    private fun generate(
        mine: Int,
        urlPath: String?,
        raw: JSONObject,
        stillShown: () -> Boolean,
        deliver: (DashboardConfig) -> Unit,
        fail: (String) -> Unit,
    ) {
        val panel = StrategyPanels.of(raw, urlPath)
        val overview = panel == null && HomeDashboardStrategy.uses(raw)
        // Home and original-states depend on this connection's confirmed user role.
        val account = if (panel == null) access() else null
        if (panel == null && !overview && account == null) return
        val (read, selected) = lock.locked {
            if (epoch != mine) return
            val selection = settings ?: return
            if (running) { again = true; return }
            running = true
            energy?.cancel()
            energy = if (overview) HomeEnergy(transport.generation) else null
            energy to selection
        }
        val startRev = registryRevision()
        val startConn = transport.generation
        val startNowMs = dev.glassworks.engine.vitro.VitroClock.now()
        val startedWords = HaText.version
        // The panels deliver only a dashboard that changed: their generations follow more than the registries.
        val home = overview || panel != null
        fun finish(config: JSONObject?, error: String?, token: StrategyToken? = null) {
            val text = if (home) config?.toString() else null
            var same = false
            val rerun = lock.locked {
                if (epoch != mine || read?.active == false) return
                running = false
                same = selected !== settings || (text != null && text == delivered)
                again.also { again = false }
            }
            val staleWords = rerun && error == null && HaText.version != startedWords
            when {
                error != null -> {
                    lock.locked { if (epoch == mine) shownPanel.failed(panel) }
                    if (stillShown()) fail(error)
                }
                staleWords -> Unit
                config != null && same && selected === settings && text != null && text == delivered && stillShown() ->
                    onConfirmed(urlPath, text, token)
                config != null && !same && !stillShown() -> lock.locked { if (epoch == mine) dropped = true }
                config != null && !same -> {
                    // Only a dashboard that went out counts as delivered: one the page didn't take doesn't hold the next back.
                    if (home) lock.locked {
                        if (epoch != mine || read?.active == false) return
                        delivered = text
                        shownPanel.delivered(panel)
                    }
                    if (read != null) beforeHomeDelivery?.invoke()
                    onConfirmed(urlPath, text, token)
                    val parsed = LovelaceParser.parseDashboard(config, text)
                    when {
                        panel == null -> if (account != null && account === access()) deliver(parsed.copy(homeAccess = account, strategyPanel = if (overview) HomeDashboardStrategy.PANEL else null, strategyToken = token))
                        panel == EnergyPanel.PANEL -> deliver(parsed.copy(namedViewsOnly = true, strategyPanel = panel))
                        else -> deliver(parsed.copy(strategyPanel = panel, strategyToken = token))
                    }
                }
            }
            if (panel == SecurityPanel.PANEL && config != null) {
                securityWatch.follow({ lock.locked { epoch == mine } }) { if (securityChanged(mine, it)) onConfigChange?.invoke() }
            }
            if (rerun && error == null) generate(mine, urlPath, raw, stillShown, deliver, fail)
        }
        when {
            panel == EnergyPanel.PANEL && !EnergyPanelRead.hasWords() -> energyWords.before {
                if (lock.locked { epoch == mine }) readPanel(panel, mine, selected, startRev, startConn, startNowMs, ::finish)
            }
            panel != null -> readPanel(panel, mine, selected, startRev, startConn, startNowMs, ::finish)
            read != null -> readHome(mine, raw, read, account?.admin == true, selected, startRev, startConn, startNowMs) { config, error, token -> homeAnswers.deliver { finish(config, error, token) } }
            else -> read(mine, account!!.admin) { inputs, error -> finish(inputs?.let { OriginalStatesStrategy.expand(raw, it) }, error) }
        }
    }

    /**
     * The Home panel's dashboard: `ha-panel-home`'s `_loadConfig` (its `home` and `security` system data; one it can't
     * read is none, as HA's panel goes on without it), `hass.config` as the connection follows it ([HaCoreConfig]) and
     * `hass.areas`, then the `home` strategy. An area list Home Assistant didn't give is the last one it did; with none
     * yet, [done] gets the read's error code, and the panel goes to HA's frontend (Vitro's again on the next connection).
     */
    private fun readHome(mine: Int, raw: JSONObject, read: HomeEnergy, admin: Boolean, selected: HomePanelSettings, startRev: Long, startConn: Int, startNowMs: Long, done: (JSONObject?, String?, StrategyToken?) -> Unit) {
        val initial = core.current
        if (HomeOverviewRead.statusOnly(initial)) {
            val now = readNow(initial, panels())
            lock.locked {
                if (epoch != mine || !read.active) return
                homeRead = now
            }
            followAlerts(mine, null)
            val makeDashboard = HomeOverviewRead.dashboardFactory(raw, initial, null, emptyMap())
            return done(makeDashboard(), null, null)
        }
        val early = if (registries != null && initial.optString("state") == "RUNNING") HomeOverviewRead.overviewCommands() else emptyMap()
        if (early.isNotEmpty()) read.start(transport, initial)
        val commands = HomeOverviewRead.commands(early)
        val sendFailed = JSONObject().put("success", false).put("error", JSONObject().put("code", HaDashboardClient.SEND_FAILED))
        var version: HomeWelcomeRead.Answer? = null
        val results = HashMap<String, JSONObject?>()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        lateinit var ask: (String, JSONObject) -> Unit
        val settle = settle@{ key: String, res: JSONObject? ->
            if (!read.active) return@settle
            if (key == "core") synchronized(results) { version = HomeWelcomeRead.answer(res) }
            // Only a home whose welcome may still show needs the version, and only until it's known.
            val settings = if (key == "home" && res?.optBoolean("success", false) == true) res.optJSONObject("result") else null
            if (settings != null && !HomeWelcomeRead.dismissed(settings.optJSONObject("value")) && homeVersionWanted()) {
                left.incrementAndGet()
                ask("core", HomeWelcomeRead.command("core"))
            }
            synchronized(results) { results[key] = if (key in early) res else res?.takeIf { it.optBoolean("success", false) } }
            if (key == "areas") res?.takeIf { it.optBoolean("success", false) }?.optJSONArray("result")?.let { lastAreas = it }
            if (key == "security") {
                val okResult = res?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
                if (okResult != null) {
                    securityChanged(mine, okResult.opt("value"))
                } else if (res != null && !HaDashboardClient.isTransportError(res)) {
                    val fallback = lock.locked { if (epoch == mine) security.readFailed() else JSONObject() }
                    synchronized(results) { results["securityFallback"] = fallback }
                }
            }
            val areaError = if (key == "areas" && results["areas"] == null) res?.optJSONObject("error")?.optString("code", "").orEmpty() else null
            if (areaError != null) synchronized(results) { results["areaError"] = JSONObject().put("code", areaError.ifEmpty { "unknown_error" }) }
            if (left.decrementAndGet() == 0) {
                val config = core.current
                val panelsNow = panels()
                val stamp = StrategyStamp.capture(config, panelsNow, startNowMs)
                lock.locked {
                    if (epoch != mine || !read.active) return@settle
                    homeRead = readNow(config, panelsNow)
                }
                results["home"]?.optJSONObject("result")?.let { onHomeSettings(it.optJSONObject("value") ?: JSONObject(), version) }
                val areas = lastAreas
                if (areas == null) return@settle done(null, results["areaError"]?.optString("code") ?: "unknown_error", null)
                // Its overview generated as HA's `hui-root` generates it ([HomeOverviewRead]).
                val security = results["security"]?.optJSONObject("result")?.optJSONObject("value") ?: results["securityFallback"]
                val known = HomeOverviewRead.Known(registries, areas, config, panelsNow?.keys.orEmpty(), admin, selected.withSecurity(security))
                val prefs = if (!HomeOverviewRead.statusOnly(config) && known.registries != null) read.start(transport, config) else null
                var usedEnergyPrefs: JSONObject? = null
                var usedStates: JSONArray? = null
                HomeOverviewRead.expand(transport, HomeOverviewRead.dashboardFactory(raw, config, areas, results), known,
                    results.filterKeys { it in early }, prefs, onOverviewMeta = { ep, st -> usedEnergyPrefs = ep; usedStates = st }) { d, alerts ->
                    if (read.active) {
                        followAlerts(mine, alerts)
                        val tok = if (d != null && startRev >= 0L) StrategyToken.forHome(startConn, startRev, stamp, results, selected, usedEnergyPrefs, alerts, usedStates) else null
                        done(d, null, tok)
                    }
                }
            }
        }
        ask = { key, msg -> if (transport.request(msg) { settle(key, it) } < 0) settle(key, sendFailed) }
        for ((key, msg) in commands) ask(key, msg)
    }

    /**
     * Wait for registries and check this user's panel list before and after the reads. A disconnect
     * waits for the next generation. A missing panel or a refused required read sends the whole page to HA.
     */
    private fun readPanel(panel: String, mine: Int, settings: HomePanelSettings, startRev: Long, startConn: Int, startNowMs: Long, done: (JSONObject?, String?, StrategyToken?) -> Unit) {
        fun reply(made: JSONObject?, error: String?, token: StrategyToken? = null) = done(made, error, token)
        if (!panelListed(panel, mine, panels()) { m, e -> reply(m, e) }) return
        val reg = registries ?: return reply(null, null)
        val connection = transport.generation
        val isEnergy = panel == EnergyPanel.PANEL
        if (settings.refused != null && access()?.admin == true) return reply(null, settings.refused)
        // `energy` lists its panel as it loads, a moment before Home Assistant's config says it's loaded.
        if (isEnergy && !EnergyPanelRead.available(core.answer)) return when {
            waitsForStart(mine) { StrategyPanels.energySupported(core.answer) } -> reply(null, null)
            else -> reply(null, HaDashboardClient.CONFIG_NOT_FOUND)
        }
        // ha-home-summary-panel-base.ts: the page on screen stays until Home Assistant runs, as its states come back an integration at a time.
        if (!isEnergy && waitsForStart(mine) { shownPanel.isShown(panel) }) return reply(null, null)
        fun commands(config: JSONObject) = if (isEnergy) EnergyPanelRead.commands() else SummaryPanelRead.commands(panel, config, settings)
        var starts = core.starts
        val results = HashMap<String, JSONObject?>()
        val left = java.util.concurrent.atomic.AtomicInteger()
        lateinit var ask: (Map<String, JSONObject>) -> Unit
        val settle = settle@{ key: String, res: JSONObject? ->
            synchronized(results) { results[key] = res }
            if (left.decrementAndGet() == 0) {
                val all = synchronized(results) { HashMap(results) }
                val panelsNow = panels()
                // Checked again as the reads end: the panels may have gone, or be a new connection's not answered yet.
                if (!panelListed(panel, mine, panelsNow) { m, e -> reply(m, e) }) return@settle
                val config = if (isEnergy) core.answer ?: return@settle reply(null, null) else core.current
                // Home Assistant has started during the reads: its states may lack what came last, so everything is read again.
                if (!isEnergy && core.starts != starts) return@settle ask(commands(config).also { starts = core.starts })
                // The first read has nothing for [configChanged] to compare with. If the config came meanwhile and needs
                // more (Maintenance's energy settings), ask for that too: each command goes out once, so this ends.
                val more = commands(config) - all.keys
                if (more.isNotEmpty()) return@settle ask(more)
                val stamp = StrategyStamp.capture(config, panelsNow, startNowMs)
                lock.locked { if (epoch == mine) homeRead = readNow(config, panelsNow) }
                if (isEnergy) return@settle EnergyPanelRead.finish(config, all, reg, { if (lock.locked { epoch == mine }) onEnergyPrefs(it) }, { ready ->
                    energyWords.load(connection, again = { lock.locked { liveRun.takeIf { epoch == mine } }?.invoke() }, ready)
                }) { made, error ->
                    // A panel on screen stays as it is until the words come. Without one, Home Assistant's page is better than none.
                    val stays = error == EnergyPanelRead.WORDS_UNREAD && lock.locked { epoch == mine && shownPanel.showing(panel) }
                    reply(made, error.takeUnless { stays })
                }
                fun ok(r: JSONObject?) = r?.optBoolean("success", false) == true
                fun noFloors(r: JSONObject?) = r === all["floors"] && r?.optJSONObject("error")?.optString("code") == "unknown_command"
                // An older Home Assistant without floors answers `unknown_command`: no floors, as `hass.floors` is then.
                // Any other refusal is HA's to answer: a view without the floors would drop their devices.
                val refused = listOf(all["states"], all["areas"], all["floors"]).firstOrNull { !ok(it) && !noFloors(it) }
                when {
                    all.values.any { it == null || HaDashboardClient.isTransportError(it) } -> reply(null, null)
                    refused != null -> reply(null, errorCode(refused))
                    else -> {
                        // HA's page tells an admin that it couldn't read the Security settings.
                        val unread = all["security"]?.takeUnless { ok(it) }
                        if (unread != null && access()?.admin == true) return@settle reply(null, errorCode(unread))
                        // A refused read leaves HA without a config: no alerts or favorites, until Home Assistant sends some.
                        val security = if (unread != null) lock.locked { if (epoch == mine) security.readFailed() else JSONObject() } else {
                            val value = all["security"]?.optJSONObject("result")?.opt("value")
                            if (panel == SecurityPanel.PANEL) securityChanged(mine, value)
                            value as? JSONObject
                        }
                        val homePanel = panelsNow?.containsKey(HomeDashboardStrategy.PANEL) == true
                        val made = try {
                            SummaryPanelRead.generate(panel, all, reg, config, homePanel, settings, security) { key, args -> panelText(key, args) }
                        } catch (_: IllegalArgumentException) {
                            // HA's strategy shows its error card for malformed system data.
                            return@settle reply(null, "unknown_error")
                        }
                        val tok = if (startRev >= 0L) StrategyToken.forSummaryPanel(panel, startConn, startRev, stamp, all, settings) else null
                        reply(made, null, tok)
                    }
                }
            }
        }
        ask = { commands ->
            left.set(commands.size)
            panelRequests.send(reg, commands, settle)
        }
        ask(commands(core.current))
    }

    /** Whether generation [mine] waits for Home Assistant to have started, if [unready] until then. [configChanged] runs it again. */
    private fun waitsForStart(mine: Int, unready: () -> Boolean): Boolean = lock.locked {
        // Under [lock], as [configChanged]'s look at the wait: the config that says it runs finds this wait, or is seen here.
        (core.starting && unready()).also { if (it && epoch == mine) shownPanel.awaitConfig() }
    }

    /**
     * `hass.localize` for the panels' strategies: HA's strings, and the integrations' words it has loaded (the Climate
     * panel names an area's sensors by `component.sensor.entity_component.<class>.name`).
     */
    private fun panelText(key: String, args: Map<String, String>): String =
        HaText.ui(key, args).ifEmpty {
            COMPONENT_NAME.matchEntire(key)?.let { m -> HaDisplay.deviceClassName(m.groupValues[1], m.groupValues[2]) }.orEmpty()
        }

    /** What happens to a page whose settings can't be read depends on the user's role. Security always waits for it. Under [lock]. */
    private fun accessKnown(panel: String?) = panelsKnown() && (panel != SecurityPanel.PANEL && settings?.refused == null || access() != null)

    /** This connection said who the user is: a page that waited for it goes on. */
    fun userKnown() { if (lock.locked { livePath in StrategyPanels.SINGLE }) configChanged() }

    private fun panelListed(panel: String, mine: Int, panelsNow: Map<String, String>?, done: (JSONObject?, String?) -> Unit): Boolean {
        // The check and the wait are one step under [lock], which [configChanged] decides under too: the panels' answer,
        // set before its [configChanged], either is seen here or sees the wait there, never between.
        val known = lock.locked {
            shownPanel.checkKnown(panel, accessKnown(panel), core.answer != null, epoch == mine, betweenPanelsCheck)
        }
        if (!known) {
            done(null, null)
            return false
        }
        if (StrategyPanels.unlisted(panel, panelsNow)) {
            done(null, lock.locked { shownPanel.unlistedError(panel, core.answer, epoch == mine) })
            return false
        }
        return true
    }

    /** Home and its summary strategies are generated only at their own panel paths. */
    fun generates(raw: JSONObject, urlPath: String?): Boolean =
        OriginalStatesStrategy.uses(raw) || urlPath == HomeDashboardStrategy.PANEL && HomeDashboardStrategy.uses(raw) ||
            StrategyPanels.of(raw, urlPath) != null

    /** Reads what the strategy needs, then [done] with it, or with the code of the first read HA refused. */
    private fun read(mine: Int, isAdmin: Boolean, done: (OriginalStatesStrategy.Inputs?, String?) -> Unit) {
        val wordsVersion = HaText.version
        val config = core.current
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
                if (left.decrementAndGet() == 0) finish(mine, wordsVersion, results, isAdmin, done)
            }
            if (sent < 0) {
                synchronized(results) { results[key] = JSONObject().put("success", false).put("error", JSONObject().put("code", HaDashboardClient.SEND_FAILED)) }
                if (left.decrementAndGet() == 0) finish(mine, wordsVersion, results, isAdmin, done)
            }
        }
    }

    private fun finish(mine: Int, wordsVersion: Long, results: Map<String, JSONObject>, isAdmin: Boolean, done: (OriginalStatesStrategy.Inputs?, String?) -> Unit) {
        // The energy card is left out when its preferences can't be read, as HA does; any other read must succeed.
        for (key in listOf("states", "entities", "devices", "areas")) {
            val res = results.getValue(key)
            if (!res.optBoolean("success", false)) {
                return done(null, res.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" })
            }
        }
        val titles = results["titles"]?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")?.optJSONObject("resources")
        val energy = results["energy"]?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
        val config = core.current
        lock.locked { if (epoch == mine) homeRead = wordsVersion }
        val inputs = inputsOf(
            states = results.getValue("states").optJSONArray("result"),
            entities = results.getValue("entities").optJSONObject("result"),
            devices = results.getValue("devices").optJSONArray("result"),
            areas = results.getValue("areas").optJSONArray("result"),
            titles = titles,
            running = config.optString("state", "RUNNING") != "NOT_RUNNING",
            recoveryMode = config.optBoolean("recovery_mode", false),
            isAdmin = isAdmin,
            energyPrefs = energy,
            titlesInHass = titlesLoaded,
        )
        if (titles != null) titlesLoaded = true
        done(inputs, null)
    }

    companion object {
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
            /** A captured page's values. On the panel the page may still be waiting for its theme. */
            cssVar: ((String) -> String)? = null,
            titlesInHass: Boolean = true,
        ): OriginalStatesStrategy.Inputs = originalStatesInputs(
            states, entities, devices, areas, titles, running, recoveryMode, isAdmin, energyPrefs, ui, compare, cssVar, titlesInHass,
        )

        /** The sensor classes the Climate panel names its areas' sensors by: their words arriving generate it again. */
        private val SENSOR_NAMES = listOf("temperature", "humidity")

        /** `component.<domain>.entity_component.<class>.name`: an integration's name for a device class. */
        private val COMPONENT_NAME = Regex("""component\.([^.]+)\.entity_component\.([^.]+)\.name""")

        /** The no-config dashboard HA's frontend shows ([OriginalStatesStrategy.defaultConfig]), in the user's language. */
        fun defaultConfig(heading: String? = null) =
            LovelaceParser.parseDashboard(OriginalStatesStrategy.defaultConfig { heading ?: HaText.ui(it) }).copy(strategyPanel = "default")
    }
}
