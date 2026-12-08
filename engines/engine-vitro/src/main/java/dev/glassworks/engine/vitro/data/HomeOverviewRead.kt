/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Home panel's overview, generated where HA's `hui-root` generates its view (`generateLovelaceViewStrategy`): the
 * `home-overview` view strategy the panel's dashboard lists ([dev.glassworks.engine.vitro.model.HomeDashboardStrategy])
 * replaced by the view [HomeOverviewStrategy] makes, over the view's own keys (`{...base, ...generated}`).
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

    /** [dashboard] with its overview generated, to [done]; as it was when there's none to make. Answers come on the socket's thread. */
    fun expand(transport: HaWsTransport, dashboard: JSONObject, known: Known, done: (JSONObject) -> Unit) {
        val views = dashboard.optJSONArray("views") ?: return done(dashboard)
        val index = (0 until views.length()).firstOrNull { views.optJSONObject(it)?.optJSONObject("strategy")?.optString("type") == "home-overview" }
        if (index == null || known.registries == null) return done(dashboard)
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
            if (left.decrementAndGet() == 0) done(generate(dashboard, index, strategy, known, predictions, synchronized(results) { HashMap(results) }))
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
    ): JSONObject {
        val registries = known.registries ?: return dashboard
        val states = results["states"]?.takeIf(::ok)?.optJSONArray("result") ?: return dashboard
        val ids = ArrayList<String>(states.length())
        val classes = HashMap<String, Any?>()
        for (i in 0 until states.length()) {
            val s = states.optJSONObject(i) ?: continue
            val id = s.optString("entity_id").ifEmpty { continue }
            ids += id
            classes[id] = s.optJSONObject("attributes")?.opt("device_class")?.takeUnless { it == JSONObject.NULL }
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
            deviceClass = { classes[it] },
            registries = reg,
            localize = { key, args -> HaText.ui(key, *args.map { (k, v) -> k to v }.toTypedArray()) },
            predictionsLoaded = predictions,
            prediction = prediction,
            panels = known.panels,
            // The energy preferences HA couldn't read are none (`getEnergyPreferences(...).catch(() => undefined)`).
            energyPrefs = results["energy"]?.takeIf(::ok)?.optJSONObject("result"),
            isAdmin = known.isAdmin,
        )
        val view = try {
            HomeOverviewStrategy.generate(strategy, inputs)
        } catch (_: HomeOverviewStrategy.ConfigError) {
            return dashboard
        }
        // The overview's taps go where HA's browser takes them from the view's address ([absolutePaths]).
        absolutePaths(view, "/${dev.glassworks.engine.vitro.model.HomeDashboardStrategy.PANEL}/${dashboard.getJSONArray("views").getJSONObject(index).optString("path")}")
        // `{...base, ...generated}`: the view's own keys (its icon and path) under the generated view's.
        val base = JSONObject(dashboard.getJSONArray("views").getJSONObject(index).toString()).apply { remove("strategy") }
        for (k in view.keys()) base.put(k, view.get(k))
        val out = JSONObject(dashboard.toString())
        out.getJSONArray("views").put(index, base)
        return out
    }
}
