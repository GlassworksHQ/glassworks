/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONObject

/** ha-panel-energy's two inputs. Each generation owns its answers, including after a reconnect. */
internal object EnergyPanelRead {
    fun commands() = linkedMapOf(
        "preferences" to EnergyRequests.prefs(),
        "settings" to JSONObject().put("type", "frontend/get_system_data").put("key", EnergyPanel.PANEL),
    )

    fun hasWords() = HaText.ui("ui.panel.energy.title.electricity").isNotBlank()

    fun available(config: JSONObject?) =
        config != null && StrategyPanels.energySupported(config) && HomeOverviewRead.loaded(config, EnergyPanel.PANEL)

    /** How a read of Home Assistant's words ended. */
    enum class Words {
        READ,

        /** Home Assistant's files couldn't be read, or not all of them. */
        UNREAD,

        /** The connection the settings came on is gone. */
        LOST,
    }

    /** The code of a panel whose words couldn't be read: Home Assistant's page has it until the next connection or Reload. */
    const val WORDS_UNREAD = "words_unread"

    /** A word 2027.1 added for this panel. Every language has it: Home Assistant fills what isn't translated yet with English. */
    private const val JANUARY_WORD = "ui.panel.energy.title." + "heat"

    /**
     * A dropped connection is retried by the next generation. A refused or incomplete setup belongs to HA. After an update of
     * Home Assistant the words can still be the last frontend's: [loadWords] reads them again first. A home that needs none of the
     * new ones is drawn even when they can't be read, and says them once they come.
     */
    fun finish(
        config: JSONObject,
        answers: Map<String, JSONObject?>,
        registries: JSONObject,
        onPrefs: (EnergyPrefs) -> Unit = {},
        loadWords: (((Words) -> Unit) -> Unit)? = null,
        done: (JSONObject?, String?) -> Unit,
    ) {
        if (answers.values.any { it == null || HaDashboardClient.isTransportError(it) }) return done(null, null)
        var wordless = false
        fun build(): Pair<JSONObject, EnergyPrefs>? {
            wordless = false
            if (!available(config)) return null
            return build(answers.getValue("preferences")!!, answers.getValue("settings")!!, registries, config) { key ->
                HaText.ui(key).also { if (it.isEmpty()) wordless = true }
            }
        }
        fun deliver(built: Pair<JSONObject, EnergyPrefs>?, words: Words) {
            if (built != null) onPrefs(built.second)
            done(built?.first, if (built != null) null else if (wordless && words == Words.UNREAD) WORDS_UNREAD else HaDashboardClient.CONFIG_NOT_FOUND)
        }
        val built = build()
        val old = HaRelease.has(HaChange.ENERGY_RESOURCES, config) && HaText.ui(JANUARY_WORD).isEmpty()
        if (loadWords == null || !wordless && !(old && built != null)) return deliver(built, Words.READ)
        loadWords { words -> if (words == Words.LOST) done(null, null) else deliver(build(), words) }
    }

    // The panel feed already has every registry. The separate display cache can still be waiting for its first reply.
    private fun areaOf(registries: JSONObject, entityId: String): String? {
        fun JSONObject.id(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
        val entry = registries.optJSONObject("entities")?.optJSONObject(entityId) ?: return null
        entry.id("area_id")?.let { return it }
        val devices = registries.optJSONObject("devices") ?: return null
        val device = entry.id("device_id")?.let(devices::optJSONObject) ?: return null
        return device.id("area_id") ?: device.id("parent_device_id")?.let(devices::optJSONObject)?.id("area_id")
    }

    private fun co2Entities(registries: JSONObject): List<String> {
        val entities = registries.optJSONObject("entities") ?: return emptyList()
        return buildList {
            for (id in entities.keys()) if (entities.optJSONObject(id)?.optString("platform") == "co2signal") add(id)
        }
    }

    fun generate(preferences: JSONObject, settings: JSONObject, registries: JSONObject = JSONObject()): JSONObject? =
        build(preferences, settings, registries)?.first

    private fun build(preferences: JSONObject, settings: JSONObject, registries: JSONObject, config: JSONObject? = null, text: (String) -> String = { HaText.ui(it) }): Pair<JSONObject, EnergyPrefs>? {
        val prefs = preferences.takeIf { it.optBoolean("success") }?.optJSONObject("result") ?: return null
        // A malformed answer mustn't become a smaller home when EnergyPrefs skips a bad entry.
        val parsed = EnergyPrefs.parse(prefs, config)
        if (config != null && EnergyResources.check(config, parsed) != null) return null
        if (!parsed.byResource) for (key in listOf("energy_sources", "device_consumption", "device_consumption_gas", "device_consumption_water")) {
            if (!prefs.has(key) && key.startsWith("device_consumption_")) continue
            val entries = prefs.optJSONArray(key) ?: return null
            if ((0 until entries.length()).any { entries.optJSONObject(it) == null }) return null
        }
        // ha-panel-energy.ts (20261125.5), _loadSystemData: both a null value and a rejected read set _config to {}.
        val value = settings.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.optJSONObject("value")
        val hidden = value?.optJSONArray("hidden_cards")
        val keys = if (hidden == null) emptySet() else (0 until hidden.length()).mapNotNull { hidden.opt(it) as? String }.toSet()
        val dashboard = EnergyPanel.dashboard(parsed, keys, { areaOf(registries, it) }, co2Entities(registries), text) ?: return null
        return dashboard to parsed
    }
}
