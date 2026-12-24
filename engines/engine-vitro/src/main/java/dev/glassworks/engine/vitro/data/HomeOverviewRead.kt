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
 * HA's Home views share a state and registry snapshot. Members get the overview, Media players, area views and Other devices.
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
        when (json) {
            is JSONObject -> for (k in json.keys().asSequence().toList()) {
                val v = json.opt(k)
                if (k == "navigation_path" && v is String && v.isNotEmpty() && !v.startsWith("/") && !SCHEME.containsMatchIn(v)) {
                    val resolved = runCatching { java.net.URI("http", "h", viewPath, null).resolve(v) }.getOrNull()
                    if (resolved != null) json.put(k, resolved.rawPath + (resolved.rawQuery?.let { "?$it" } ?: "") + (resolved.rawFragment?.let { "#$it" } ?: ""))
                } else {
                    absolutePaths(v, viewPath)
                }
            }
            is JSONArray -> for (i in 0 until json.length()) absolutePaths(json.opt(i), viewPath)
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
    )

    /**
     * The alert entities a generated overview follows ([ids]) and the severities it was generated with ([severities]):
     * HA generates the view again when one of them resolves to another (`shouldRegenerate`).
     */
    class Alerts(val strategy: JSONObject, val ids: List<String>, val severities: List<String?>)

    /**
     * [dashboard] with its overview generated, to [done] with the overview's [Alerts]; as it was when there's none to
     * make. Null while it can't be made yet (the registry feed hasn't answered, or the connection dropped): the feed's
     * next answer or the reconnect generates it again, and the page isn't sent to HA's frontend for a blip. Answers come
     * on the socket's thread.
     */
    fun expand(transport: HaWsTransport, dashboard: JSONObject, known: Known, done: (JSONObject?, Alerts?) -> Unit) {
        val views = dashboard.optJSONArray("views") ?: return done(dashboard, null)
        val index = (0 until views.length()).firstOrNull { views.optJSONObject(it)?.optJSONObject("strategy")?.optString("type") == "home-overview" }
            ?: return done(dashboard, null)
        if (known.registries == null) return done(null, null)
        val strategy = views.getJSONObject(index).getJSONObject("strategy")
        val components = known.haConfig.optJSONArray("components")
        fun loaded(c: String) = components != null && (0 until components.length()).any { components.optString(it) == c }
        val predictions = loaded("usage_prediction")
        val commands = linkedMapOf(
            "states" to JSONObject().put("type", "get_states"),
            "floors" to JSONObject().put("type", HassRegistries.Kind.FLOORS.command),
        )
        if (loaded("energy")) commands["energy"] = JSONObject().put("type", "energy/get_prefs")
        if (HomeOverviewStrategy.asksForPrediction(strategy, predictions)) commands["prediction"] = JSONObject().put("type", "usage_prediction/common_control")
        val results = HashMap<String, JSONObject?>()
        val left = java.util.concurrent.atomic.AtomicInteger(commands.size)
        val settle = { key: String, res: JSONObject? ->
            synchronized(results) { results[key] = res }
            if (left.decrementAndGet() == 0) {
                val all = synchronized(results) { HashMap(results) }
                // A dropped connection isn't Home Assistant's answer: nothing now, the reconnect asks again.
                if (all.values.any { it == null || HaDashboardClient.isTransportError(it) }) done(null, null)
                else generate(dashboard, index, strategy, known, predictions, all).let { (d, a) -> done(d, a) }
            }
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
            energyPrefs = results["energy"]?.takeIf(::ok)?.optJSONObject("result"),
            isAdmin = known.isAdmin,
        )
        val out = JSONObject(dashboard.toString())
        val views = out.getJSONArray("views")
        fun expandView(i: Int, generated: JSONObject) {
            val base = views.getJSONObject(i)
            absolutePaths(generated, "/${HomeDashboardStrategy.PANEL}/${base.getString("path")}")
            base.remove("strategy")
            for (key in generated.keys()) base.put(key, generated.get(key))
        }
        // HA's home-area strategy reads hass.user when generated. A role change alone doesn't regenerate it.
        // Leave both strategies intact for admins so HA can open Edit area and Assign area in place.
        val areas = if (known.isAdmin) null else HomeAreaStrategy(inputs, attributes::get)
        for (i in 0 until views.length()) {
            val config = views.getJSONObject(i).optJSONObject("strategy") ?: continue
            when (config.optString("type")) {
                "home-media-players" -> expandView(i, HomeMediaPlayersStrategy.generate(inputs))
                "home-area" -> if (areas != null) reg.areas[config.optString("area")]?.let { expandView(i, areas.generate(it)) }
                "home-other-devices" -> if (!known.isAdmin) expandView(i, HomeOtherDevicesStrategy.generate(inputs))
            }
        }
        try {
            expandView(index, HomeOverviewStrategy.generate(strategy, inputs))
        } catch (_: HomeOverviewStrategy.ConfigError) {
            return out to null
        }
        val alerts = Alerts(strategy, HomeOverviewStrategy.alertEntityIds(strategy),
            HomeOverviewStrategy.alertSeverities(strategy, inputs::hasState, inputs.deviceClass))
        return out to alerts
    }
}
