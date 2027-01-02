/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.HomeAreaStrategy
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeMediaPlayersStrategy
import dev.glassworks.engine.vitro.model.HomeOtherDevicesStrategy
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Home views share a state and registry snapshot. Only administrators' Other devices views keep their strategy.
 * Each generated view replaces its strategy and keeps its own path, title and icon.
 *
 * It reads what HA's overview reads from `hass`: `get_states` (`hass.states`, in Home Assistant's order), the entity and
 * device registries (the registry feed's), the area and floor lists (`hass.areas` and `hass.floors` in their registries'
 * order), `hass.panels`, `energy/get_prefs` with the energy integration loaded, and `usage_prediction/common_control`
 * with the usage prediction integration loaded. Without the states or the registries there's no overview to make: the
 * view keeps its strategy, and goes to HA's frontend whole. So does a view HA's strategy throws on
 * ([HomeOverviewStrategy.ConfigError]), where HA's page shows its own error.
 */
internal object HomeOverviewRead {
    /**
     * Every `navigation_path` in [json] that has no scheme, resolved as a browser resolves it against [viewPath], the
     * view's own address (`/home/overview`): HA's `navigate("areas-kitchen")` from there opens `/home/areas-kitchen`.
     * The overview's area cards and devices tile name their views so; Vitro navigates by absolute paths.
     */
    fun absolutePaths(json: Any?, viewPath: String) {
        val base = runCatching { java.net.URI("http", "h", viewPath, null) }.getOrNull() ?: return
        absolutePaths(json, base)
    }

    private fun absolutePaths(json: Any?, base: java.net.URI) {
        when (json) {
            is JSONObject -> for (k in json.keys()) {
                val v = json.opt(k)
                if (k == "navigation_path" && v is String && v.isNotEmpty() && !v.startsWith("/") && !SCHEME.containsMatchIn(v)) {
                    val resolved = runCatching { base.resolve(v) }.getOrNull()
                    if (resolved != null) json.put(k, resolved.rawPath + (resolved.rawQuery?.let { "?$it" } ?: "") + (resolved.rawFragment?.let { "#$it" } ?: ""))
                } else {
                    absolutePaths(v, base)
                }
            }
            is JSONArray -> for (i in 0 until json.length()) absolutePaths(json.opt(i), base)
        }
    }

    private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")

    /** What HA's overview reads besides the network: the registries, the area list, `hass.config`, `hass.panels`, the user. */
    class Known(
        val registries: JSONObject?,
        val areas: JSONArray,
        val haConfig: JSONObject,
        val panels: Set<String>,
        val isAdmin: Boolean,
        val settings: HomePanelSettings = HomePanelSettings(),
    )

    /**
     * The alert entities a generated overview follows ([ids]) and the severities it was generated with ([severities]):
     * HA generates the view again when one of them resolves to another (`shouldRegenerate`).
     */
    class Alerts(val strategy: JSONObject, val ids: List<String>, val severities: List<String?>)

    fun loaded(config: JSONObject, component: String): Boolean {
        val components = config.optJSONArray("components") ?: return false
        return (0 until components.length()).any { components.optString(it) == component }
    }

    fun overviewCommands() = linkedMapOf(
        "states" to JSONObject().put("type", "get_states"),
        "floors" to JSONObject().put("type", HassRegistries.Kind.FLOORS.command),
    )

    fun statusOnly(config: JSONObject) = config.optString("state") == "NOT_RUNNING" || config.optBoolean("recovery_mode")

    fun commands(early: Map<String, JSONObject>) = linkedMapOf(
        "home" to JSONObject().put("type", "frontend/get_system_data").put("key", "home"),
        "security" to JSONObject().put("type", "frontend/get_system_data").put("key", "security"),
        "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
    ).apply { putAll(early) }

    /** The same strategy and inputs generate a fresh dashboard for each delivery, including a late energy answer. */
    fun dashboardFactory(raw: JSONObject, config: JSONObject, areas: JSONArray?, results: Map<String, JSONObject?>): () -> JSONObject {
        val strategy = HomeDashboardStrategy.config(
            results["home"]?.optJSONObject("result")?.optJSONObject("value"),
            results["security"]?.optJSONObject("result")?.optJSONObject("value") ?: results["securityFallback"],
        ).getJSONObject("strategy")
        raw.optJSONObject("strategy")?.let { own -> own.keys().forEach { k -> if (!strategy.has(k)) strategy.put(k, own.get(k)) } }
        val inputs = HomeDashboardStrategy.Inputs(
            running = config.optString("state") != "NOT_RUNNING",
            recoveryMode = config.optBoolean("recovery_mode"),
            areas = HomeDashboardStrategy.areasOf(areas),
            localize = { HaText.ui(it) },
        )
        return { HomeDashboardStrategy.generate(strategy, inputs) }
    }

    /**
     * The result of [makeDashboard] with its overview generated, to [done] with the overview's [Alerts]. Unchanged if there's none to
     * make. Null while it can't be made yet (the registry feed hasn't answered, or the connection dropped): the feed's
     * next answer or the reconnect generates it again, and the page isn't sent to HA's frontend for a blip. Answers come
     * on the socket thread or, when energy is slow, from the deadline callback.
     */
    fun expand(
        transport: HaWsTransport,
        makeDashboard: () -> JSONObject,
        known: Known,
        early: Map<String, JSONObject?>,
        energy: HomeEnergy?,
        onOverviewMeta: (JSONObject?, JSONArray?) -> Unit = { _, _ -> },
        done: (JSONObject?, Alerts?) -> Unit,
    ) {
        val dashboard = makeDashboard()
        val views = dashboard.optJSONArray("views") ?: return done(dashboard, null)
        val index = (0 until views.length()).firstOrNull { views.optJSONObject(it)?.optJSONObject("strategy")?.optString("type") == "home-overview" }
            ?: return done(dashboard, null)
        if (known.registries == null) return done(null, null)
        val strategy = views.getJSONObject(index).getJSONObject("strategy")
        val predictions = loaded(known.haConfig, "usage_prediction")
        val commands = overviewCommands().apply { keys.removeAll(early.keys) }
        if (HomeOverviewStrategy.asksForPrediction(strategy, predictions)) commands["prediction"] = JSONObject().put("type", "usage_prediction/common_control")
        val results = HashMap(early)
        fun finish() {
            val all = synchronized(results) { HashMap(results) }
            if (all.values.any { it == null || HaDashboardClient.isTransportError(it) }) return done(null, null)
            // The skeleton belongs to this generation. A late energy answer gets a fresh one, never a
            // mutation of the config the user can already see.
            var first = true
            fun render(prefs: JSONObject?) {
                val own = if (first) dashboard else makeDashboard()
                first = false
                onOverviewMeta(prefs, all["states"]?.takeIf(::ok)?.optJSONArray("result"))
                val (expanded, alerts) = generate(own, index, strategy, known, predictions, all, prefs)
                done(expanded, alerts)
            }
            if (energy == null || "energy" !in known.panels) render(null) else energy.receive(::render)
        }
        if (commands.isEmpty()) return finish()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        val settle = { key: String, res: JSONObject? ->
            synchronized(results) { results[key] = res }
            if (left.decrementAndGet() == 0) finish()
        }
        for ((key, msg) in commands) if (transport.request(msg) { settle(key, it) } < 0) settle(key, null)
    }

    private fun ok(res: JSONObject?) = res?.optBoolean("success", false) == true

    private fun generate(
        dashboard: JSONObject,
        index: Int,
        strategy: JSONObject,
        known: Known,
        predictions: Boolean,
        results: Map<String, JSONObject?>,
        energyPrefs: JSONObject?,
    ): Pair<JSONObject, Alerts?> {
        val registries = known.registries ?: return dashboard to null
        val states = results["states"]?.takeIf(::ok)?.optJSONArray("result") ?: return dashboard to null
        val ids = ArrayList<String>(states.length())
        val attributes = HashMap<String, JSONObject>()
        for (i in 0 until states.length()) {
            val s = states.optJSONObject(i) ?: continue
            val id = s.optString("entity_id").ifEmpty { continue }
            ids += id
            s.optJSONObject("attributes")?.let { attributes[id] = it }
        }
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
        // An older Home Assistant without floors answers an error: no floors, as `hass.floors` is then.
        val floors = list(results["floors"]?.takeIf(::ok)?.optJSONArray("result"))
        val reg = HomeEntityFilters.Registries.of(
            registries.optJSONObject(HassRegistries.Kind.ENTITIES.key),
            registries.optJSONObject(HassRegistries.Kind.DEVICES.key),
            list(known.areas),
            floors,
        )
        val prediction = results["prediction"]?.let { res ->
            if (ok(res)) {
                val e = res.optJSONObject("result")?.optJSONArray("entities")
                HomeOverviewStrategy.Prediction.Entities((0 until (e?.length() ?: 0)).mapNotNull { e!!.opt(it) as? String })
            } else {
                HomeOverviewStrategy.Prediction.Failed
            }
        }
        val inputs = HomeOverviewStrategy.Inputs(
            entityIds = ids,
            deviceClass = { attributes[it]?.opt("device_class")?.takeUnless { value -> value == JSONObject.NULL } },
            registries = reg,
            localize = { key, args -> HaText.ui(key, *args.map { (k, v) -> k to v }.toTypedArray()) },
            predictionsLoaded = predictions,
            prediction = prediction,
            panels = known.panels,
            // The energy preferences HA couldn't read are none (`getEnergyPreferences(...).catch(() => undefined)`).
            energyPrefs = energyPrefs,
            isAdmin = known.isAdmin,
            hidden = known.settings.hidden,
        )
        val views = dashboard.getJSONArray("views")
        fun expandView(i: Int, generated: JSONObject) {
            val base = views.getJSONObject(i)
            absolutePaths(generated, "/${HomeDashboardStrategy.PANEL}/${base.getString("path")}")
            base.remove("strategy")
            for (key in generated.keys()) base.put(key, generated.get(key))
        }
        val areas = HomeAreaStrategy(inputs, attributes::get, HaRelease.has(HaChange.HOME_AREA_NAMES, known.haConfig), known.settings.lights)
        for (i in 0 until views.length()) {
            val config = views.getJSONObject(i).optJSONObject("strategy") ?: continue
            when (config.optString("type")) {
                "home-media-players" -> expandView(i, HomeMediaPlayersStrategy.generate(inputs))
                "home-area" -> reg.areas[config.optString("area")]?.let { expandView(i, areas.generate(it, config.optBoolean("home_panel"))) }
                "home-other-devices" -> expandView(i, HomeOtherDevicesStrategy.generate(inputs, config.optBoolean("home_panel")))
            }
        }
        try {
            expandView(index, HomeOverviewStrategy.generate(strategy, inputs))
        } catch (_: HomeOverviewStrategy.ConfigError) {
            return dashboard to null
        }
        // January's card now follows the alert entities directly, including changes of severity.
        if (inputs.hidden != null) return dashboard to null
        val alerts = Alerts(strategy, HomeOverviewStrategy.alertEntityIds(strategy),
            HomeOverviewStrategy.alertSeverities(strategy, inputs::hasState, inputs.deviceClass))
        return dashboard to alerts
    }
}
