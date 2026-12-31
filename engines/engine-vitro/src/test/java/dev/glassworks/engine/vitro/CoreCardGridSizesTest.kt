/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridSize
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What each of Home Assistant's own cards answers to `getGridOptions()`, read in frontend 20260930.5, 20261028.8 and
 * 20261125.5: the size it takes in a section, and the least and the most a dashboard can give it (#4236). A new card
 * type has to be put in one of the two lists here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoreCardGridSizesTest {
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun size(json: String) = HaGridSize.of(card(json))

    /** One card's answer. Columns null: "full". Rows null: "auto". A bound null: the card gives none. */
    private class Answer(val json: String, val columns: Int?, val rows: Int?, val minColumns: Int?, val minRows: Int?, val maxRows: Int? = null)

    private val answers = listOf(
        Answer("""{"type": "alert", "entity": "binary_sensor.a"}""", 6, 1, 6, 1),
        // `vertical` from 2026.11 on.
        Answer("""{"type": "alert", "entity": "binary_sensor.a", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "area", "area": "a"}""", 6, 3, 6, 3),
        Answer("""{"type": "area", "area": "a", "display_type": "compact"}""", 6, 1, 6, 1),
        Answer("""{"type": "area", "area": "a", "display_type": "compact", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "button", "entity": "light.a"}""", 6, 2, 2, 2),
        Answer("""{"type": "button", "entity": "light.a", "show_name": false}""", 3, 1, 2, 1),
        Answer("""{"type": "entity-button", "entity": "light.a"}""", 6, 2, 2, 2),
        Answer("""{"type": "calendar", "entities": ["calendar.a"]}""", 12, 6, 4, 4),
        Answer("""{"type": "clock"}""", 6, 1, 3, 1, 4),
        Answer("""{"type": "clock", "title": "A"}""", 6, 1, 3, 1, 4),
        Answer("""{"type": "clock", "clock_size": "medium"}""", 6, 2, 4, 1, 4),
        Answer("""{"type": "clock", "clock_size": "medium", "title": "A"}""", 6, 2, 4, 2, 4),
        Answer("""{"type": "clock", "clock_size": "large"}""", 6, 2, 6, 2, 4),
        Answer("""{"type": "clock", "clock_style": "analog"}""", 6, 2, 2, 2),
        Answer("""{"type": "clock", "clock_style": "analog", "title": "A"}""", 6, 2, 2, 3),
        Answer("""{"type": "clock", "clock_style": "analog", "clock_size": "medium"}""", 6, 3, 5, 3),
        Answer("""{"type": "clock", "clock_style": "analog", "clock_size": "medium", "title": "A"}""", 6, 3, 5, 4),
        Answer("""{"type": "clock", "clock_style": "analog", "clock_size": "large"}""", 6, 4, 6, 4),
        Answer("""{"type": "clock", "clock_style": "analog", "clock_size": "large", "title": "A"}""", 6, 4, 6, 5),
        // From 2026.11 on.
        Answer("""{"type": "date"}""", 6, 1, 4, 1, 4),
        Answer("""{"type": "date", "date_size": "medium"}""", 6, 2, 5, 1, 4),
        Answer("""{"type": "date", "date_size": "medium", "title": "A"}""", 6, 2, 5, 2, 4),
        // 6 by 2 before 2027.1.
        Answer("""{"type": "date", "date_size": "large"}""", 12, 3, 6, 2, 4),
        Answer("""{"type": "discovered-devices"}""", 6, 1, 6, 1),
        Answer("""{"type": "discovered-devices", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "distribution"}""", 12, null, 3, null),
        Answer("""{"type": "energy-date-selection"}""", 12, 1, null, null),
        Answer("""{"type": "energy-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "power-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "water-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "water-flow-sankey"}""", 12, 6, 6, 2),
        // From 2026.12 on.
        Answer("""{"type": "gas-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "gas-flow-sankey"}""", 12, 6, 6, 2),
        // From 2027.1 on.
        Answer("""{"type": "heat-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "energy-resource-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "energy-resource-flow-sankey"}""", 12, 6, 6, 2),
        Answer("""{"type": "entities", "entities": ["light.a"]}""", 12, null, 3, null),
        Answer("""{"type": "entity", "entity": "sensor.a"}""", 6, 2, 6, 2),
        Answer("""{"type": "sensor", "entity": "sensor.a"}""", 6, 2, 6, 2),
        Answer("""{"type": "error"}""", 6, 1, 6, 1),
        // HA has no card of that name: its error card.
        Answer("""{"type": "section"}""", 6, 1, 6, 1),
        // From 2026.11 on. A 2026.10 gives none (docs/vitro-differences.md).
        Answer("""{"type": "gauge", "entity": "sensor.a"}""", 12, null, null, 2),
        Answer("""{"type": "heading"}""", null, null, 3, null),
        Answer("""{"type": "history-graph", "entities": ["sensor.a"]}""", 12, null, 6, 2),
        Answer("""{"type": "home-summary", "summary": "light"}""", 6, 1, 6, 1),
        Answer("""{"type": "home-summary", "summary": "light", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "humidifier", "entity": "humidifier.a"}""", 12, 5, 6, 2),
        Answer("""{"type": "humidifier", "entity": "humidifier.a", "features": [{"type": "toggle"}, {"type": "toggle"}]}""", 12, 7, 6, 4),
        Answer("""{"type": "iframe", "url": "https://example.com"}""", null, 4, 3, 2),
        Answer("""{"type": "logbook", "entities": ["light.a"]}""", 12, 6, 6, 3),
        Answer("""{"type": "logbook", "entities": ["light.a"], "title": ""}""", 12, 6, 6, 3),
        Answer("""{"type": "logbook", "entities": ["light.a"], "title": "A"}""", 12, 6, 6, 4),
        Answer("""{"type": "map", "entities": ["person.a"]}""", null, 4, 6, 2),
        Answer("""{"type": "repairs"}""", 6, 1, 6, 1),
        Answer("""{"type": "repairs", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "shortcut"}""", 6, 1, 6, 1),
        Answer("""{"type": "shortcut", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "statistic", "entity": "sensor.a", "stat_type": "mean", "period": {}}""", 6, 2, 6, 2),
        Answer("""{"type": "statistics-graph", "entities": ["sensor.a"]}""", 12, null, 6, 3),
        Answer("""{"type": "thermostat", "entity": "climate.a"}""", 12, 5, 6, 2),
        Answer("""{"type": "thermostat", "entity": "climate.a", "features": [{"type": "toggle"}]}""", 12, 6, 6, 3),
        Answer("""{"type": "tile", "entity": "light.a"}""", 6, 1, 6, 1),
        Answer("""{"type": "tile", "entity": "light.a", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "tile", "entity": "light.a", "features": [{"type": "toggle"}], "features_position": "inline"}""", 6, 1, 12, 1),
        Answer("""{"type": "toggle-group", "entities": ["light.a"]}""", 6, 1, 6, 1),
        Answer("""{"type": "toggle-group", "entities": ["light.a"], "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "updates"}""", 6, 1, 6, 1),
        Answer("""{"type": "updates", "vertical": true}""", 6, 2, 3, 2),
        Answer("""{"type": "weather-forecast", "entity": "weather.a", "forecast_type": "daily"}""", 12, 4, 5, 3),
        Answer("""{"type": "weather-forecast", "entity": "weather.a", "forecast_type": "hourly"}""", 12, 3, 5, 3),
        Answer("""{"type": "weather-forecast", "entity": "weather.a", "forecast_type": "daily", "show_current": false}""", 12, 3, 4, 2),
        Answer("""{"type": "weather-forecast", "entity": "weather.a", "show_forecast": false}""", 12, 2, 4, 2),
    )

    /** HA's cards with no `getGridOptions()`: 12 columns, rows for their content, no bounds. */
    private val noAnswer = setOf(
        "alarm-panel", "conditional", "empty-state", "energy-carbon-consumed-gauge", "energy-compare",
        "energy-devices-detail-graph", "energy-devices-graph", "energy-distribution", "energy-gas-graph", "energy-heat-graph", "energy-resource-graph", "gas-devices-graph", "gas-devices-detail-graph", "water-devices-graph", "water-devices-detail-graph", "heat-devices-graph", "heat-devices-detail-graph", "energy-grid-balance",
        "energy-grid-neutrality-gauge", "energy-self-sufficiency-gauge", "energy-solar-consumed-gauge", "energy-solar-graph",
        "energy-sources-table", "energy-usage-graph", "energy-water-graph", "entity-filter", "glance", "grid",
        "horizontal-stack", "light", "markdown", "media-control", "picture", "picture-elements", "picture-entity",
        "picture-glance", "plant-status", "power-sources-graph", "recovery-mode", "shopping-list", "starting", "timer-list",
        "todo-list", "vertical-stack",
    )

    @Test fun everyCoreCardIsInOneOfTheLists() {
        val listed = answers.map { card(it.json).type }.toSet()
        assertEquals("in both lists", emptySet<String>(), listed intersect noAnswer)
        assertEquals((VitroSupport.CORE_CARD_TYPES + VitroSupport.HA_ONLY_CARD_TYPES).sorted(), (listed + noAnswer).sorted())
    }

    @Test fun eachCardGivesHasAnswer() {
        for (a in answers) {
            val c = card(a.json)
            assertEquals("${a.json}: size", HaGridSize(a.columns, a.rows), HaGridSize.defaults(c))
            assertEquals("${a.json}: least", HaGridSize(a.minColumns, a.minRows), HaGridSize.minimums(c))
            assertEquals("${a.json}: most", HaGridSize(null, a.maxRows), HaGridSize.maximums(c))
        }
        for (type in noAnswer) {
            val c = card("""{"type": "$type"}""")
            // A card its own setConfig refuses is HA's error card.
            if (dev.glassworks.engine.vitro.model.HaConfigErrors.of(c) != null) continue
            assertEquals(type, HaGridSize(12, null), HaGridSize.defaults(c))
            assertEquals(type, HaGridSize(null, null), HaGridSize.minimums(c))
            assertEquals(type, HaGridSize(null, null), HaGridSize.maximums(c))
        }
    }

    /** `computeCardGridSize`: a dashboard's `columns` and `rows` stay within the card's bounds. */
    @Test fun aDashboardsSizeIsKeptWithinTheCardsBounds() {
        for (a in answers) {
            fun asked(options: String) = size(JSONObject(a.json).put("grid_options", JSONObject(options)).toString())
            assertEquals(a.json, HaGridSize(a.minColumns ?: 1, a.minRows ?: 1), asked("""{"columns": 1, "rows": 1}"""))
            assertEquals(a.json, HaGridSize(12, a.maxRows ?: 9), asked("""{"columns": 12, "rows": 9}"""))
            // Neither "full" nor "auto" is a number to keep within them.
            assertEquals(a.json, HaGridSize(null, null), asked("""{"columns": "full", "rows": "auto"}"""))
        }
    }

    /** `hui-card.getGridOptions`: `{...elementOptions, ...configOptions}`, so a bound of the dashboard's replaces the card's. */
    @Test fun aDashboardsOwnBoundsReplaceTheCards() {
        fun logbook(options: String) = size("""{"type": "logbook", "entities": ["light.a"], "grid_options": $options}""")
        assertEquals("the card's least", HaGridSize(6, 3), logbook("""{"columns": 3, "rows": 1}"""))
        assertEquals("a lower one", HaGridSize(6, 2), logbook("""{"columns": 3, "rows": 1, "min_rows": 2}"""))
        assertEquals("a higher one", HaGridSize(12, 8), logbook("""{"min_rows": 8}"""))
        assertEquals("an empty one is none", HaGridSize(6, 1), logbook("""{"columns": 3, "rows": 1, "min_rows": null}"""))
        assertEquals("the most comes after the least", HaGridSize(12, 2), logbook("""{"rows": 1, "max_rows": 2}"""))
        assertEquals("an empty size is the grid's own", HaGridSize(12, null), logbook("""{"columns": null, "rows": null}"""))

        fun clock(options: String) = size("""{"type": "clock", "grid_options": $options}""")
        assertEquals("the card's most", HaGridSize(6, 4), clock("""{"rows": 6}"""))
        assertEquals("a higher one", HaGridSize(6, 5), clock("""{"rows": 6, "max_rows": 5}"""))
        assertEquals("the card's most, past the dashboard's least", HaGridSize(6, 4), clock("""{"rows": 6, "min_rows": 6}"""))
        // The old layout_options' columns are three of these each.
        assertEquals(HaGridSize(9, 2), size("""{"type": "logbook", "entities": ["light.a"], "layout_options": {"grid_columns": 3, "grid_rows": 1, "grid_min_rows": 2}}"""))
        // Not both: grid_options wins whole.
        assertEquals(HaGridSize(12, 3), size("""{"type": "logbook", "entities": ["light.a"], "grid_options": {"rows": 1}, "layout_options": {"grid_columns": 3, "grid_min_rows": 1}}"""))
    }
}
