/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.GeneratedDashboards
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.JsSort
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Vitro's port of HA's `original-states` strategy gives what HA's own generator gives. Each fixture under
 * `original-states/` holds a made-up home (Home Assistant's answers: `get_states`, the registries, the `title`
 * translations) and, as `expected`, the view HA's frontend generated from it: `tools/vitro-parity/original-states-oracle.mjs`
 * runs HA's `generate-lovelace-config.ts` itself, at the pinned build, on the same answers.
 */
class OriginalStatesStrategyTest {
    private fun fixture(name: String): JSONObject =
        JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/original-states/$name.json")!!.readBytes().toString(Charsets.UTF_8))

    private fun inputs(fx: JSONObject): OriginalStatesStrategy.Inputs {
        val ui = fx.optJSONObject("ui") ?: JSONObject()
        val css = fx.optJSONObject("css_vars") ?: JSONObject()
        return GeneratedDashboards.inputsOf(
            states = fx.getJSONArray("states"),
            entities = fx.getJSONObject("entities"),
            devices = fx.getJSONArray("devices"),
            areas = fx.getJSONArray("areas"),
            titles = fx.optJSONObject("titles"),
            running = fx.optBoolean("running", true),
            recoveryMode = fx.optBoolean("recovery_mode", false),
            isAdmin = fx.optBoolean("is_admin", false),
            energyPrefs = fx.optJSONObject("energy_prefs"),
            // HA's `fill` of `{name}` placeholders, as the oracle's localize does.
            ui = { key, args -> args.entries.fold(ui.optString(key, "")) { s, (k, v) -> s.replace("{$k}", v) } },
            // Node's Intl.Collator(undefined): the oracle runs in en-US.
            compare = HaStringCompare(Locale.US),
            cssVar = { css.optString(it, "") },
            // A page's first generation, unless the fixture is a later one (`titles_loaded`).
            titlesInHass = fx.optBoolean("titles_loaded", false),
        )
    }

    private fun generated(name: String): Pair<JSONObject, JSONObject> {
        val fx = fixture(name)
        val strategy = fx.optJSONObject("strategy") ?: JSONObject().put("type", "original-states")
        return fx.getJSONObject("expected") to OriginalStatesStrategy.generateView(strategy, inputs(fx))
    }

    /** JSON equality as HA's objects compare: keys in any order, lists in order. */
    private fun canonical(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().sorted().associateWith { canonical(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { canonical(v.get(it)) }
        is Number -> v.toDouble()
        JSONObject.NULL -> null
        else -> v
    }

    private fun assertSameView(name: String) {
        val (expected, actual) = generated(name)
        assertEquals("$name: the view HA generates", canonical(expected).toString(), canonical(actual).toString())
    }

    @Test
    fun aHomeWithAreasDevicesAndHiddenEntitiesIsGeneratedAsHaDoes() = assertSameView("home")

    @Test
    fun legacyGroupsPeopleAndTheAreaOptionsAreGeneratedAsHaDoes() = assertSameView("groups")

    @Test
    fun energyTheMapAndHidingEntitiesWithoutAnAreaAreGeneratedAsHaDoes() = assertSameView("options")

    @Test
    fun aHomeWithNothingToShowGetsHaEmptyState() = assertSameView("empty")

    @Test
    fun theFixturesCoverWhatTheTestsClaim() {
        // Guards against a fixture refreshed into something trivial: each still exercises its paths.
        val home = generated("home").first.toString()
        assertTrue("an area card", "\"title\":\"Living Room\"" in home)
        assertTrue("an unnamed service device, titled as HA's Lovelace page titles it", "\"title\":\"\"" in home)
        assertTrue("devices in numeric order", home.indexOf("Power strip 2\"") < home.indexOf("Power strip 10\""))
        val groups = generated("groups").first.toString()
        assertTrue("a person's initials", "SLP%3C" in groups)
        assertTrue("legacy groups", "Downstairs" in groups && "show_header_toggle" in groups)
        assertTrue(generated("options").first.toString().contains("energy-distribution"))
        assertEquals("panel", generated("empty").first.optString("type"))
    }

    @Test
    fun aPersonWithNoPictureKeepsTheViewNativeWithHaInitials() {
        // HA's initials are a `data:image/svg+xml` picture that MdSvg draws exactly (#1603): the card is claimed
        // natively, and so is the whole generated view. Another data: image MdSvg can't draw still sends it to HA.
        val generatedView = generated("groups").second
        val grid = Regex(""""image":"(data:[^"]+)"""").find(generatedView.toString())!!.groupValues[1]
        val initials = JSONObject().put("type", "picture-entity").put("entity", "person.sam").put("image", grid)
        assertEquals(emptyList<String>(), dev.glassworks.engine.vitro.compat.NativeOptions.cardReasons("picture-entity", initials))
        // The generated grid of pictures, initials included, keeps its view native (the fixture's other cards test
        // other paths, a legacy group's header toggle among them).
        val cards = generatedView.getJSONArray("cards")
        val personGrid = (0 until cards.length()).map { cards.getJSONObject(it) }.single { it.optString("type") == "grid" }
        assertNull(WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject().put("cards", JSONArray().put(personGrid)))))
        val filtered = JSONObject(initials.toString()).put("image", grid.replace("%3Cg%3E", "%3Cg filter='url(%23x)'%3E"))
        assertTrue(dev.glassworks.engine.vitro.compat.NativeOptions.cardReasons("picture-entity", filtered).isNotEmpty())
        val picture = JSONObject(initials.toString()).put("image", "/api/image/serve/abc/512x512")
        assertEquals(emptyList<String>(), dev.glassworks.engine.vitro.compat.NativeOptions.cardReasons("picture-entity", picture))
    }

    @Test
    fun aStartingOrRecoveringHomeAssistantGetsHaOwnCards() {
        val fx = fixture("home")
        val starting = OriginalStatesStrategy.generateView(JSONObject(), GeneratedDashboards.inputsOf(fx.getJSONArray("states"), fx.getJSONObject("entities"), fx.getJSONArray("devices"), fx.getJSONArray("areas"), null, running = false, ui = { _, _ -> "" }))
        assertEquals("starting", starting.getJSONArray("cards").getJSONObject(0).getString("type"))
        val recovery = OriginalStatesStrategy.generateView(JSONObject(), GeneratedDashboards.inputsOf(fx.getJSONArray("states"), fx.getJSONObject("entities"), fx.getJSONArray("devices"), fx.getJSONArray("areas"), null, recoveryMode = true, ui = { _, _ -> "" }))
        assertEquals("recovery-mode", recovery.getJSONArray("cards").getJSONObject(0).getString("type"))
    }

    @Test
    fun aStrategyDashboardBecomesOneGeneratedViewAndKeepsItsOtherKeys() {
        val fx = fixture("home")
        val raw = JSONObject().put("title", "Overview").put("strategy", JSONObject().put("type", "original-states").put("hide_energy", true))
        assertTrue(OriginalStatesStrategy.uses(raw))
        val out = OriginalStatesStrategy.expand(raw, inputs(fx))
        assertFalse(out.has("strategy"))
        assertEquals("Overview", out.getString("title"))
        val views = out.getJSONArray("views")
        assertEquals(1, views.length())
        // The dashboard's one view has no saved path or title (`{strategy}` alone): HA routes to it by its index.
        val expected = JSONObject(fx.getJSONObject("expected").toString()).apply { remove("path"); remove("title") }
        assertEquals(canonical(expected).toString(), canonical(views.getJSONObject(0)).toString())
        // Parsed, it's an ordinary dashboard: no strategy left for WebFallback to send to HA's frontend.
        val parsed = LovelaceParser.parseDashboard(out)
        assertFalse(parsed.strategy)
        assertFalse(parsed.views.single().strategy)
        assertTrue(parsed.views.single().cards.isNotEmpty())
    }

    @Test
    fun aStrategyViewIsGeneratedOverItsOwnKeysAndTheOtherViewsStay() {
        val fx = fixture("home")
        val saved = JSONObject().put("title", "Mine").put("path", "mine").put("cards", JSONArray().put(JSONObject().put("type", "markdown").put("content", "hi")))
        val strategyView = JSONObject().put("title", "Everything").put("icon", "mdi:home").put("path", "all")
            .put("strategy", JSONObject().put("type", "original-states"))
        val raw = JSONObject().put("views", JSONArray().put(saved).put(strategyView))
        assertTrue(OriginalStatesStrategy.uses(raw))
        val views = OriginalStatesStrategy.expand(raw, inputs(fx)).getJSONArray("views")
        assertEquals(canonical(saved).toString(), canonical(views.getJSONObject(0)).toString())
        val view = views.getJSONObject(1)
        // `{...base, ...generated}` makes the view's content, and its icon stays; but HA's tabs and routing read the
        // saved view, so its path and title are the saved ones, not the generated `default_view` and "Home".
        assertEquals("all", view.getString("path"))
        assertEquals("Everything", view.getString("title"))
        assertEquals("mdi:home", view.getString("icon"))
        assertFalse(view.has("strategy"))
        assertEquals(canonical(fx.getJSONObject("expected").getJSONArray("cards")).toString(), canonical(view.getJSONArray("cards")).toString())
    }

    @Test
    fun anotherStrategyIsLeftToHaFrontend() {
        val raw = JSONObject().put("strategy", JSONObject().put("type", "areas"))
        assertFalse(OriginalStatesStrategy.uses(raw))
        val view = JSONObject().put("views", JSONArray().put(JSONObject().put("strategy", JSONObject().put("type", "map"))))
        assertFalse(OriginalStatesStrategy.uses(view))
    }

    @Test
    fun aDashboardWithNoConfigGetsHaDefaultSectionsView() {
        val config = OriginalStatesStrategy.defaultConfig { if (it == "ui.panel.lovelace.editor.section.default_section_title") "New section" else "" }
        val view = config.getJSONArray("views").getJSONObject(0)
        assertEquals("sections", view.getString("type"))
        val section = view.getJSONArray("sections").getJSONObject(0)
        assertEquals("grid", section.getString("type"))
        val heading = section.getJSONArray("cards").getJSONObject(0)
        assertEquals("heading", heading.getString("type"))
        assertEquals("New section", heading.getString("heading"))
        val parsed = LovelaceParser.parseDashboard(config)
        assertEquals(1, parsed.views.size)
    }

    @Test
    fun v8SortKeepsV8OrderForAComparatorThatSaysNaN() {
        // `order[a] - order[b]` with one order missing: NaN, "equal". V8 keeps [b, a, c] apart from its run and
        // insertion steps, as HA's groups land (the groups fixture checks it end to end).
        val order = mapOf("a" to 2.0, "c" to 1.0)
        val sorted = JsSort.sorted(listOf("a", "b", "c", "d")) { x, y ->
            val ox = order[x]; val oy = order[y]
            if (ox == null || oy == null) Double.NaN else ox - oy
        }
        assertEquals(listOf("a", "b", "c", "d"), sorted)
        assertEquals(listOf(1, 2, 3), JsSort.sorted(listOf(3, 2, 1)) { x, y -> (x - y).toDouble() })
        assertEquals(listOf(1, 1, 2, 3), JsSort.sorted(listOf(2, 1, 3, 1)) { x, y -> (x - y).toDouble() })
        // Ties keep their order through the reversed first run and the insertions: V8's sort is stable.
        val tied = JsSort.sorted(listOf(1 to "a", 0 to "b", 1 to "c", 0 to "d")) { x, y -> (x.first - y.first).toDouble() }
        assertEquals(listOf("b", "d", "a", "c"), tied.map { it.second })
    }

    @Test
    fun stringCompareSortsNumbersByValueAndIgnoresCaseFirst() {
        val c = HaStringCompare(Locale.US)
        assertEquals(listOf("Room 2", "Room 9", "Room 10"), listOf("Room 10", "Room 2", "Room 9").sortedWith(c))
        assertEquals(listOf("room a", "Room B"), listOf("Room B", "room a").sortedWith(c))
        assertTrue(c.compare("kitchen", "Kitchen") != 0)
        // Android 6's approximation (this host JVM has no android.icu): digit runs equal by value are equal, as ICU's
        // numeric collation has them, so a stable sort keeps them as given; the rest still breaks ties by accent and case.
        assertEquals("Lamp 02 and Lamp 2 collate equal", 0, c.compare("Lamp 02", "Lamp 2"))
        assertEquals(listOf("Lamp 2", "Lamp 02", "lamp 3"), listOf("Lamp 2", "Lamp 02", "lamp 3").sortedWith(c))
        assertTrue("case still breaks a tie", c.compare("lamp 02", "Lamp 2") < 0)
    }
}
