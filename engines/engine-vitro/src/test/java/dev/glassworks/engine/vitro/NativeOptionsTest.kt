/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.ButtonCardTemplates
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityCase
import dev.glassworks.engine.vitro.parity.ParityFiles
import dev.glassworks.engine.vitro.parity.ParityRoute
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The strict compat rule (#799 item 0g): a native card claims a config only when it draws every option and value in
 * it as HA does ([NativeOptions], `native-options.json`). Anything else goes to an island (a custom card) or HA's
 * frontend (a built-in card, or a custom card holding built-in ones, [WebFallback]). The cases in
 * `native-options-cases.json` are the auditors' findings and plain configs that must stay native; the site's checker
 * reads the same file (vitroCompat.test.ts), so the two can't route a config differently.
 * With Android's JSON, which keeps the keys in order as a panel does: a layout-card's later key goes over an earlier one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NativeOptionsTest {
    private val cases = JSONObject(
        javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/compat/native-options-cases.json")!!.use { it.readBytes().toString(Charsets.UTF_8) },
    )

    private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }

    @Test fun onlyTheWebpageWithAUrlConsumesAnIsland() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[
            {"type":"iframe"}, {"type":"iframe","url":null}, {"type":"iframe","url":"https://example.com/"}
        ]}"""))
        assertEquals(1, IslandBudget.islandCount(view, IslandScripts.ANY))
        assertEquals(1, CompatChecker.islands(view, iframes = true).size)
    }

    /** The route Vitro takes for a view, and its first reason: HA's frontend, an island (every script a resource), or native. */
    private fun route(viewRaw: JSONObject): Pair<String, String?> {
        val view = LovelaceParser.parseView(0, viewRaw)
        WebFallback.viewReason(view)?.let { return "frontend" to it }
        fun island(c: CardConfig): CardConfig? =
            if (c.inIsland(IslandScripts.ANY)) c else CardRouter.producedCards(c).firstNotNullOfOrNull { island(it.value) }
        val found = CardRouter.viewRoots(view).firstNotNullOfOrNull { island(it.card) }
        return if (found != null) "island" to found.compat.reasons.first() else "native" to null
    }

    private fun checkCase(what: String, viewRaw: JSONObject, case: JSONObject) {
        val (route, reason) = route(viewRaw)
        assertEquals("$what: $reason", case.getString("route"), route)
        if (case.has("reason")) assertEquals(what, case.getString("reason"), reason)
        // The view itself can stay native even when opening its pop-up needs Home Assistant.
        if (case.has("nativePopUp")) {
            val popup = LovelaceParser.parseView(0, viewRaw).popUps.getValue(case.getString("nativePopUp"))
            assertTrue("$what: ${popup.card.unsupportedOptions}", popup.card.unsupportedOptions.isEmpty())
        }
    }

    /**
     * HA's Home overview for a home with nothing set up yet, as HA's own strategy generates it (the oracle fixtures
     * `home-overview-oracle.mjs` wrote from frontend 20261125.1): its welcome, the `empty-state` card with its icon
     * buttons, draws natively, "Add new device"'s `fire-dom-event` included (#1728: on the Home panel its tap hands off
     * to HA's integrations page, HomePanelAddDeviceTest). Any other `fire-dom-event` still falls back.
     */
    @Test
    fun theEmptyHomesWelcomeDrawsNativelyWithItsAddDeviceEvent() {
        val dir = java.io.File("src/test/resources/dev/glassworks/engine/vitro/home-overview")
        for (name in listOf("empty-home")) {
            val view = JSONObject(java.io.File(dir, "$name.json").readText()).getJSONObject("expected")
            assertTrue("$name: HA's welcome has icon buttons", view.toString().contains("\"icon\":\"mdi:plus\""))
            val (route, reason) = route(view)
            assertEquals("$name: $reason", "native", route)
            // Another event on the same button still goes to HA's frontend.
            val card = view.getJSONArray("cards").getJSONObject(view.getJSONArray("cards").length() - 1)
            for (other in listOf(
                JSONObject().put("action", "fire-dom-event").put("home_panel", JSONObject().put("type", "edit_area").put("device_id", "d1")),
                JSONObject().put("action", "fire-dom-event").put("home_panel", JSONObject().put("type", "assign_area").put("device_id", 7)),
                JSONObject().put("action", "fire-dom-event").put("browser_mod", JSONObject().put("service", "browser_mod.popup")),
                JSONObject().put("action", "fire-dom-event"),
                JSONObject().put("action", "fire-dom-event").put("home_panel", JSONObject().put("type", "add_integration")).put("browser_mod", JSONObject()),
            )) {
                card.getJSONArray("buttons").getJSONObject(0).put("tap_action", other)
                val (with, why) = route(view)
                assertEquals("$name with $other: $why", "frontend", with)
                assertTrue("$name with $other: $why", why!!.startsWith("`empty-state` `buttons[0].tap_action"))
            }
        }
    }

    @Test
    fun homeAreaBadgesKeepTheirColorsWithoutClaimingUnrelatedOptions() {
        fun badge(id: String, color: String) = JSONObject().put("type", "entity").put("entity", id).put("color", color)
        fun check(b: JSONObject) = route(JSONObject().put("badges", JSONArray().put(b))).first
        for (color in listOf("red", "indigo", "purple")) {
            assertEquals("native", check(badge("sensor.room", color)))
            assertEquals("native", check(badge("switch.room", color)))
            assertEquals("frontend", check(badge("sensor.room", color).put("display_type", "compact")))
        }
    }

    @Test fun autoEntitiesCountsOnlyIslandsInTheExplicitGrid() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[{
            "type":"custom:auto-entities","card_param":"cards",
            "card":{"type":"grid","cards":[{"type":"tile","entity":"light.porch"},{"type":"custom:acme-card"}]},
            "filter":{"include":[{"domain":"light","options":{"type":"tile"}}]}
        }]}"""))
        assertEquals(1, IslandBudget.islandCount(view, IslandScripts.ANY))
        assertEquals("custom:acme-card", CompatChecker.islands(view).single().verdict.type)
        assertFalse(CompatChecker.check(view).notes.any { it.second == WebFallback.MATCHED_ROWS_NOTE })
    }

    @Test
    fun eachFindingFallsBackAndEachPlainConfigStaysNative() {
        for (c in objects(cases.getJSONArray("cards"))) {
            // As the dashboard's parse merges them.
            val dashboard = JSONObject().put("button_card_templates", c.optJSONObject("templates")).put("views", JSONArray().put(JSONObject().put("cards", JSONArray().put(c.getJSONObject("card")))))
            checkCase(c.getString("what"), ButtonCardTemplates.expandDashboard(dashboard).getJSONArray("views").getJSONObject(0), c)
        }
        for (c in objects(cases.getJSONArray("views"))) checkCase(c.getString("what"), c.getJSONObject("view"), c)
    }

    /**
     * A key HA never reads is one HA ignores (ha-reads.json, from HA's source): Vitro ignores it too, on a card's or a
     * view's own config. A key HA does read and Vitro doesn't claim still falls back.
     */
    @Test
    fun aKeyHaNeverReadsIsIgnoredAndOneItReadsStillFallsBack() {
        fun card(type: String, json: String) = NativeOptions.cardReasons(type, JSONObject(json).put("type", type))
        assertEquals(emptyList<String>(), card("history-graph", """{"entities": ["sensor.a"], "refresh_interval": 30, "id": "g"}"""))
        assertEquals(emptyList<String>(), card("iframe", """{"url": "https://example.com", "name": "Page"}"""))
        assertEquals(emptyList<String>(), card("picture-entity", """{"entity": "camera.door", "title": "Door"}"""))
        assertEquals(emptyList<String>(), card("entity", """{"entity": "light.a", "title": "Lamp"}"""))
        assertEquals(emptyList<String>(), card("glance", """{"entities": ["sensor.a"], "column_width": "25%"}"""))
        assertEquals(emptyList<String>(), NativeOptions.viewReasons(JSONObject("""{"id": "home", "title": "Home", "cards": []}""")))
        // HA reads these, and Vitro doesn't draw them: they fall back as before.
        assertEquals(listOf("`entities` `footer.type: custom:banner` isn't drawn natively: Vitro draws HA's buttons, graph and picture header and footer (#861), and no other type"), card("entities", """{"entities": ["light.a"], "footer": {"type": "custom:banner"}}"""))
        assertEquals(listOf("`picture-entity` `show_entity_picture: true` isn't drawn natively"), card("picture-entity", """{"entity": "light.a", "show_entity_picture": true}"""))
        // card-mod 4 doesn't read a card's `style:` (#3681); mod-card, which does, keeps it.
        assertEquals(emptyList<String>(), card("tile", """{"entity": "light.a", "style": "ha-card { color: red; }"}"""))
        // Only the card's own top level: a feature's, a row's or a section's keys are checked as before.
        assertEquals(listOf("`tile` `features[0].id` isn't drawn natively"), card("tile", """{"entity": "light.a", "features": [{"type": "toggle", "id": "f"}]}"""))
        // A card HA's reads aren't fully known for, or a custom card, keeps every key it doesn't claim falling back.
        assertEquals(listOf("`picture-elements` `id` isn't drawn natively"), card("picture-elements", """{"image": "/local/plan.png", "elements": [], "id": "p"}"""))
        // Markdown passes `this._config` into Jinja `variables`: a key counts once the template says config (#3682).
        assertEquals(emptyList<String>(), card("markdown", """{"content": "Hi", "name": "Notes"}"""))
        assertEquals(listOf("`markdown` `name` isn't drawn natively"), card("markdown", """{"content": "{{ config.name }}", "name": "Notes"}"""))
        // `hass-action` carries a gauge's and an entity-button's whole config to handleAction, which reads neither key.
        assertEquals(emptyList<String>(), card("gauge", """{"entity": "sensor.a", "title": "Ink"}"""))
        assertEquals(emptyList<String>(), card("entity-button", """{"entity": "light.a", "title": "Lamp"}"""))
        // The statistics graph hands its config to EnergyCollectionController, which branches.mjs can't follow.
        assertEquals(listOf("`statistics-graph` `id` isn't drawn natively"), card("statistics-graph", """{"entities": ["sensor.a"], "id": "s"}"""))
        assertEquals(listOf("`custom:mushroom-entity-card` `id` isn't drawn natively"), card("custom:mushroom-entity-card", """{"entity": "light.a", "id": "m"}"""))
    }

    /**
     * A key HA never reads passes only if Vitro's card ignores it too: the parser drops it from a built-in card's
     * config, so a card that read it for something of its own (a heading's `title`, a tile's `layout`, an entities
     * card's `state_filter`) can't draw it. A custom card's config is left as it is.
     */
    @Test
    fun theParserDropsWhatHaNeverReadsFromABuiltInCard() {
        val heading = LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Lights", "title": "Not shown", "subtitle": "Nor this"}"""))
        assertEquals(listOf("heading", "type"), heading.raw.keys().asSequence().toList().sorted())
        val tile = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a", "layout": "vertical", "id": "t"}"""))
        assertFalse(tile.raw.has("layout"))
        assertFalse(tile.raw.has("id"))
        assertEquals("light.a", tile.entity)
        // An entities card's own `state_filter` is a key HA's entities card doesn't read: every row shows.
        val entities = LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["light.a"], "state_filter": ["on"]}"""))
        assertFalse(entities.raw.has("state_filter"))
        // Inside a stack too, and the stack's own `id` with it.
        val stack = LovelaceParser.parseCard(JSONObject("""{"type": "vertical-stack", "id": "s", "cards": [{"type": "iframe", "url": "https://example.com", "name": "n"}]}"""))
        assertFalse(stack.raw.has("id"))
        assertFalse(stack.childCards.single().raw.has("name"))
        // A legacy `style:` stays, and falls back.
        assertTrue(LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a", "style": "x"}""")).raw.has("style"))
        // A custom card, and a built-in card whose reads aren't all known (markdown exposes `config` to Jinja), keep every key.
        assertTrue(LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-entity-card", "entity": "light.a", "id": "m"}""")).raw.has("id"))
        assertTrue(LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/local/a.png", "elements": [], "id": "p"}""")).raw.has("id"))
        assertTrue(LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "Hi", "name": "n"}""")).raw.has("name"))
        // A config without such keys is the parsed one itself, not a copy.
        val plain = JSONObject("""{"type": "tile", "entity": "light.a"}""")
        assertTrue(LovelaceParser.parseCard(plain).raw === plain)
    }

    /**
     * entity-filter's `conditions`: HA's addEntityToCondition aims a group's `conditions` given as one object, not a
     * list, too (`ensureArray`), so the row it matches shows.
     */
    @Test
    fun anEntityFilterGroupOfOneConditionObjectIsAimedAtTheRow() {
        val on = dev.glassworks.engine.vitro.data.EntityState("light.a", "on", emptyMap())
        val lookup: (String) -> dev.glassworks.engine.vitro.data.EntityState? = { if (it == "light.a") on else null }
        for (group in listOf("and", "or")) {
            val conditions = org.json.JSONArray("""[{"condition": "$group", "conditions": {"condition": "state", "state": "on"}}]""")
            assertTrue(group, dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(conditions, "light.a").all { it.evaluate(lookup) })
        }
        val not = org.json.JSONArray("""[{"condition": "not", "conditions": {"condition": "state", "state": "off"}}]""")
        assertTrue(dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(not, "light.a").all { it.evaluate(lookup) })
        // Two levels deep, each a single object: every level is aimed.
        val nested = org.json.JSONArray("""[{"condition": "and", "conditions": {"condition": "or", "conditions": {"condition": "state", "state": "on"}}}]""")
        assertTrue(dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(nested, "light.a").all { it.evaluate(lookup) })
        // A single-object group inside a list inside another single-object group: the innermost state is aimed too.
        val deep = org.json.JSONArray("""[{"condition": "and", "conditions": {"condition": "or", "conditions": [
            {"condition": "not", "conditions": {"condition": "state", "state": "off"}}]}}]""")
        assertTrue(dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(deep, "light.a").all { it.evaluate(lookup) })
        // And one that must not match: aimed at the row, `on` isn't `off`.
        val deepMiss = org.json.JSONArray("""[{"condition": "and", "conditions": {"condition": "or", "conditions": [
            {"condition": "and", "conditions": {"condition": "state", "state": "off"}}]}}]""")
        assertFalse(dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(deepMiss, "light.a").all { it.evaluate(lookup) })
    }

    /** HA's normalizeSectionConfig: a section's `title` becomes a heading card ahead of its cards, and goes. */
    @Test
    fun aSectionTitleBecomesAHeadingCard() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"type": "sections", "sections": [
            {"type": "grid", "title": "Kitchen", "cards": [{"type": "tile", "entity": "light.a"}]},
            {"type": "grid", "title": "", "cards": [{"type": "tile", "entity": "light.b"}]}]}"""))
        val (titled, untitled) = view.sections
        assertNull(titled.title)
        assertEquals(listOf("heading", "tile"), titled.cards.map { it.type })
        assertEquals("Kitchen", titled.cards[0].raw.getString("heading"))
        assertEquals(listOf("tile"), untitled.cards.map { it.type })
        // A heading card's own `entities` are badges too (migrateHeadingCardConfig).
        val heading = LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Hi", "badges": [{"entity": "light.a"}], "entities": [{"entity": "fan.b"}]}"""))
        assertEquals(2, dev.glassworks.engine.vitro.cards.HeadingCardView.headingBadges(heading.raw).length())
    }

    /** ha-reads.json names HA's own cards that native-options.json declares, each with every key its spec claims. */
    @Test
    fun haReadsListsDeclaredBuiltInCardsOnly() {
        val cards = NativeOptions.haReads.getJSONObject("cards")
        assertTrue(cards.length() > 25)
        for (type in cards.keys()) {
            assertFalse(type, type.startsWith("custom:"))
            assertTrue("$type isn't declared", type in NativeOptions.declaredTypes)
            val keys = cards.getJSONArray(type).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
            assertTrue("$type: style", "style" in keys)
            assertTrue("$type: type", "type" in keys)
        }
        assertTrue(NativeOptions.haReads.getJSONArray("view").toString(), (0 until NativeOptions.haReads.getJSONArray("view").length()).any { NativeOptions.haReads.getJSONArray("view").getString(it) == "sections" })
    }

    /** No regression in native coverage: every committed parity case routes where it says, `native` unless it says not. */
    @Test
    fun everyParityCorpusCaseRoutesWhereItSays() {
        val wrong = ParityCase.loadAll(ParityFiles.committed).mapNotNull { case ->
            val (route, why) = ParityRoute.of(case, ParityFiles.committed) ?: return@mapNotNull null
            if (route == case.route) null else "${case.id}: routes `$route` (${why}), the case says `${case.route}`"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun everyCardVitroDrawsIsDeclaredAndOnlyThose() {
        // button-card has its own, finer checker (ButtonCardCompat).
        val expected = VitroSupport.CORE_CARD_TYPES + VitroSupport.HACS_CARD_TYPES - "custom:button-card"
        assertEquals(expected.sorted(), NativeOptions.declaredTypes.sorted())
    }

    /** Every spec in the file is one the checker reads, and every `@def` resolves: a typo can't pass every config. */
    @Test
    fun theDeclarationIsWellFormed() {
        val schema = NativeOptions.schema
        val defs = schema.getJSONObject("defs")
        val forms = setOf("values", "pattern", "range", "entity", "keys", "list", "anyOf", "by", "gap", "dataImage", "sheet", "paint")
        fun walk(spec: Any?, at: String) {
            when (spec) {
                "any", "text" -> Unit
                is String -> {
                    assertTrue("$at: `$spec`", spec.startsWith("@"))
                    assertTrue("$at: no def `$spec`", defs.has(spec.substring(1)))
                }
                is JSONObject -> {
                    val form = spec.keys().asSequence().filter { it in forms }.toList()
                    assertEquals("$at: one form per spec, not $form", 1, form.size)
                    val extra = spec.keys().asSequence().filter { it !in forms && it != "why" && it != "note" && !(form.single() == "by" && it in setOf("default", "cases", "own")) && !(form.single() == "keys" && (it == "required" || it == "others" || it == "names" || it == "notNull")) && !(form.single() == "sheet" && it == "controlLine") && !(form.single() == "list" && it == "array") && !(form.single() == "range" && it in setOf("exclusive", "numberOnly", "integer")) }.toList()
                    assertTrue("$at: unknown fields $extra", extra.isEmpty())
                    when (form.single()) {
                        "keys" -> spec.getJSONObject("keys").let { k ->
                            k.keys().forEach { walk(k.get(it), "$at.$it") }
                            if (spec.has("others")) walk(spec.get("others"), "$at.(others)")
                            if (spec.has("names")) walk(spec.get("names"), "$at.(names)")
                            spec.optJSONArray("required")?.let { r -> (0 until r.length()).forEach { i -> assertTrue("$at: required `${r.get(i)}` isn't a key", k.has(r.getString(i))) } }
                        }
                        "list" -> walk(spec.get("list"), "$at[]")
                        "paint" -> assertTrue("$at: a paint", spec.getString("paint") in setOf("color", "background", "border", "mix"))
                        "sheet" -> {
                            if (spec.has("controlLine")) {
                                assertEquals("$at: unknown sheet control", "jinja", spec.get("controlLine"))
                            }
                            spec.getJSONObject("sheet").let { s -> s.keys().forEach { walk(s.get(it), "$at {$it}") } }
                        }
                        "anyOf" -> spec.getJSONArray("anyOf").let { a -> (0 until a.length()).forEach { walk(a.get(it), "$at|$it") } }
                        "by" -> spec.getJSONObject("cases").let { c -> c.keys().forEach { walk(c.get(it), "$at<$it>") } }
                        "pattern" -> Regex(spec.getString("pattern"))
                        "range" -> {
                            for (key in listOf("numberOnly", "integer")) {
                                if (spec.has(key)) assertTrue("$at: boolean $key", spec.get(key) is Boolean)
                            }
                            assertEquals("$at: [min, max]", 2, spec.getJSONArray("range").length())
                            spec.optJSONArray("exclusive")?.let { e -> for (i in 0 until e.length()) assertTrue("$at: exclusive min or max", e.getString(i) in setOf("min", "max")) }
                        }
                        "values", "entity" -> assertTrue("$at: a list", spec.get(form.single()) is JSONArray)
                        "gap" -> assertTrue("$at: why", spec.getString("gap").isNotBlank())
                        "dataImage" -> spec.getJSONObject("dataImage").let { d ->
                            assertTrue("$at: maxChars", d.getInt("maxChars") > 0)
                            d.getJSONObject("svg").getJSONObject("values").let { v -> v.keys().forEach { Regex(v.getString(it)) } }
                            walk(d.get("otherwise"), "$at.(otherwise)")
                        }
                    }
                }
                else -> throw AssertionError("$at: not a spec: $spec")
            }
        }
        defs.keys().forEach { walk(defs.get(it), "defs.$it") }
        schema.getJSONObject("common").let { c -> c.keys().forEach { walk(c.get(it), "common.$it") } }
        schema.getJSONObject("cards").let { c -> c.keys().forEach { walk(c.get(it), it) } }
        walk(schema.get("view"), "view")
    }

    /** Reasons go to logcat and the HUD: an entity id, a path, a URL or a template never shows in one. */
    @Test
    fun reasonsNameKeysAndKindsNeverTheDashboardsText() {
        val card = JSONObject(
            """{"type": "tile", "entity": "light.secret_room", "color": "red",
                "tap_action": {"action": "navigate", "navigation_path": "https://example.test/secret-room", "secret_key{{ x }}": 1},
                "features": [{"type": "https://example.test/x?token=abc"}]}""",
        )
        val reasons = NativeOptions.cardReasons("tile", card)
        assertTrue(reasons.toString(), reasons.size >= 3)
        for (r in reasons) for (secret in listOf("secret", "example.test", "token", "{{")) assertFalse(r, secret in r)
        val rows = NativeOptions.cardReasons("entities", JSONObject("""{"type": "entities", "entities": [{"type": "climate-entity", "entity": "light.secret_place"}]}"""))
        assertTrue(rows.toString(), rows.single().contains("climate-entity") && "secret" !in rows.single())
    }

    @Test
    fun aRangeTakesFiniteNumbersOnlyAndARequiredKeyMustBeThere() {
        assertTrue(NativeOptions.cardReasons("logbook", JSONObject("""{"type": "logbook", "hours_to_show": "NaN"}""")).isNotEmpty())
        assertTrue(NativeOptions.cardReasons("logbook", JSONObject("""{"type": "logbook", "hours_to_show": 24}""")).isEmpty())
        // stack-in-card's flags don't depend on each other.
        fun keep(k: String) = NativeOptions.cardReasons("custom:stack-in-card", JSONObject("""{"type": "custom:stack-in-card", "cards": [], "keep": $k}"""))
        assertTrue(keep("""{"box_shadow": true}""").isEmpty())
        assertTrue(keep("""{"background": false, "box_shadow": true}""").isEmpty())
        assertFalse(keep("""{"box_shadow": "yes"}""").isEmpty())
        assertTrue(keep("""{"background": true, "box_shadow": true}""").isEmpty())
        assertTrue(keep("""{"border_radius": true}""").isEmpty())
        // A mini-graph-card entity object without `entity` is missing a required key.
        val entry = NativeOptions.cardReasons("custom:mini-graph-card", JSONObject("""{"type": "custom:mini-graph-card", "entities": [{"name": "Bare"}]}"""))
        assertTrue(entry.toString(), entry.any { "entities[0].entity` (missing)" in it })
    }

    @Test
    fun aNullValueIsAnAbsentOption() {
        assertTrue(NativeOptions.cardReasons("tile", JSONObject("""{"type": "tile", "entity": "light.a", "color": null}""")).isEmpty())
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a", "double_tap_action": null}"""))))
    }

    /** Bubble Card's `styles` (#3545): the same texts as the audit script's and the site's tests. */
    @Test
    fun aSheetsListsHoldWhatTheySayAndNothingElse() {
        val cases = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/compat/bubble-styles-cases.json")!!.readBytes().toString(Charsets.UTF_8))
        for ((def, okKey, noKey) in listOf(Triple("bubbleStyles", "ok", "no"), Triple("bubblePopUpStyles", "popUpOk", "popUpNo"))) {
            val ok = cases.getJSONArray(okKey)
            for (i in 0 until ok.length()) assertEquals("$def: ${ok.getString(i)}", emptyList<String>(), NativeOptions.defReasons(def, ok.getString(i)))
            val no = cases.getJSONArray(noKey)
            for (i in 0 until no.length()) no.getJSONObject(i).let { c ->
                assertEquals("$def: ${c.getString("css")}", listOf("it (${c.getString("why")}) isn't drawn natively: Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles"), NativeOptions.defReasons(def, c.getString("css")))
            }
        }
    }
}
