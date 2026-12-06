/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.theme.HaRootVars
import org.json.JSONArray
import org.json.JSONObject

/**
 * The dashboards HA's frontend makes up itself, made here instead so Vitro draws them natively:
 *
 * - **No saved config** (`lovelace/config` answers `config_not_found`): HA's frontend shows one sections view headed
 *   "New section" ([OriginalStatesStrategy.defaultConfig]). Except the default dashboard when HA has no dashboard
 *   called `lovelace`: HA's frontend sends that to its Home panel (`/home`), which stays HA's frontend's.
 * - **`strategy: {type: original-states}`**, on the dashboard or a view: HA's old auto-generated Overview, generated
 *   from every entity's state and the registries as HA's frontend does ([OriginalStatesStrategy]). It's generated
 *   again whenever a registry changes, as HA's view does (`checkStrategyShouldRegenerate`: the entity, device, area and
 *   floor registries). A state change alone doesn't, in HA either.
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
) {
    private val lock = OrderedLock(OrderedLock.LEAF, "GeneratedDashboards", leaf = true)

    /** Bumped by every [start] and [stop]: a generation for an older one delivers nothing. */
    private var epoch = 0
    private var unwatch: (() -> Unit)? = null
    private var running = false
    private var again = false

    /**
     * HA's page has loaded the `title` translations ([OriginalStatesStrategy.Inputs.titlesInHass]): once one generation
     * has, on this client's connections (HA's page keeps them for its life, a reconnect too).
     */
    @Volatile private var titlesLoaded = false

    /**
     * Generates [raw] (a config [OriginalStatesStrategy.uses]) for [urlPath] now and on every registry change, until
     * [stop] or the next [start]. Each result goes to [deliver] while [stillShown] holds; a read Home Assistant refused
     * goes to [fail] with its error code, once.
     */
    fun start(raw: JSONObject, stillShown: () -> Boolean, deliver: (dev.glassworks.engine.vitro.model.DashboardConfig) -> Unit, fail: (String) -> Unit) {
        val mine = lock.locked {
            epoch++
            running = false
            again = false
            epoch
        }
        unwatch?.invoke()
        val run = { generate(mine, raw, stillShown, deliver, fail) }
        // The feed calls back at once when it has the registries, and again on every change: each is a generation.
        val handle = watchRegistries { _ -> run() }
        val keep = lock.locked { if (epoch == mine) { unwatch = handle; true } else false }
        if (!keep) handle()
    }

    /**
     * Stops regenerating (another dashboard, a config without the strategy, or the page left the dashboards). True when
     * a dashboard was being generated: one the page comes back to must be fetched and generated again.
     */
    fun stop(): Boolean {
        val handle = lock.locked {
            epoch++
            running = false
            again = false
            unwatch.also { unwatch = null }
        }
        handle?.invoke()
        return handle != null
    }

    private fun generate(mine: Int, raw: JSONObject, stillShown: () -> Boolean, deliver: (dev.glassworks.engine.vitro.model.DashboardConfig) -> Unit, fail: (String) -> Unit) {
        val go = lock.locked {
            if (epoch != mine) return
            if (running) { again = true; return }
            running = true
            true
        }
        if (!go) return
        read { inputs, error ->
            val rerun = lock.locked {
                if (epoch != mine) return@read
                running = false
                again.also { again = false }
            }
            when {
                error != null -> if (stillShown()) fail(error)
                inputs != null && stillShown() -> deliver(LovelaceParser.parseDashboard(OriginalStatesStrategy.expand(raw, inputs)))
            }
            if (rerun && error == null) generate(mine, raw, stillShown, deliver, fail)
        }
    }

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

        /** The no-config dashboard HA's frontend shows ([OriginalStatesStrategy.defaultConfig]), in the user's language. */
        fun defaultConfig() = LovelaceParser.parseDashboard(OriginalStatesStrategy.defaultConfig { HaText.ui(it) })
    }
}
