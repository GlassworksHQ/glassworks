/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.ButtonCardJs
import dev.glassworks.engine.vitro.cards.ButtonCardSheet
import dev.glassworks.engine.vitro.cards.ButtonCardStates
import dev.glassworks.engine.vitro.cards.ButtonCardTemplates
import dev.glassworks.engine.vitro.cards.CssGridSpec
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * custom:button-card's config without a view: dashboard templates, `[[[ ]]]` JavaScript, `state:` matching with
 * JavaScript's comparisons, its grid stylesheet, and which configs Vitro draws natively. Pure JVM.
 */
class ButtonCardModelTest {
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun state(s: String, attrs: Map<String, Any?> = emptyMap()) = EntityState("sensor.x", s, attrs)

    @Test
    fun templatesMergeLikeButtonCard() {
        val dashboard = JSONObject("""{
            "button_card_templates": {
              "base": {"color_type": "card", "styles": {"card": [{"height": "80px"}]}, "state": [{"id": "on", "value": "on", "color": "red"}]},
              "big": {"template": "base", "size": "60%", "styles": {"card": [{"padding": "4px"}]}, "extra_styles": "a { }"}
            },
            "views": [{"cards": [
              {"type": "custom:button-card", "template": "big", "entity": "light.a", "state": [{"id": "on", "icon": "mdi:sun"}, {"value": "off", "color": "blue"}], "extra_styles": "b { }"},
              {"type": "vertical-stack", "cards": [{"type": "custom:button-card", "template": ["base", "missing"]}]}
            ]}]
        }""")
        val parsed = LovelaceParser.parseDashboard(dashboard)
        val c = parsed.views[0].cards[0].raw
        assertFalse(c.has("template"))
        assertEquals("card", c.getString("color_type"))
        assertEquals("60%", c.getString("size"))
        // Lists concatenate, in template order.
        assertEquals("""[{"height":"80px"},{"padding":"4px"}]""", c.getJSONObject("styles").getJSONArray("card").toString())
        // `state` entries with the same id merge; the others follow.
        val states = c.getJSONArray("state")
        assertEquals(2, states.length())
        assertEquals("red", states.getJSONObject(0).getString("color"))
        assertEquals("mdi:sun", states.getJSONObject(0).getString("icon"))
        assertEquals("blue", states.getJSONObject(1).getString("color"))
        // Each level's extra_styles, in merge order, as one sheet.
        assertEquals("a { }\nb { }", c.getString("extra_styles"))
        // A missing template leaves the config as it was: the island shows button-card's own error.
        val missing = parsed.views[0].cards[0 + 1].childCards[0]
        assertTrue(missing.raw.has("template"))
        assertEquals(CardRoute.ISLAND, missing.compat.route)
        assertTrue(missing.compat.reasons.single(), "button_card_templates" in missing.compat.reasons.single())
        // The reason names the option, never the dashboard's template name.
        assertFalse(missing.compat.reasons.single(), "missing" in missing.compat.reasons.single())
        // The dashboard object itself is left alone.
        assertTrue(dashboard.getJSONArray("views").getJSONObject(0).getJSONArray("cards").getJSONObject(0).has("template"))
    }

    @Test
    fun templateFromTemplatesUrlNamesTheOption() {
        for (urlJson in listOf("\"/local/templates.yaml\"", "[\"/local/a.yaml\", \"/local/b.yaml\"]")) {
            val raw = JSONObject("""{
                "button_card_templates_url": $urlJson,
                "button_card_templates": {"local": {"color_type": "card"}},
                "views": [{"cards": [
                    {"type": "custom:button-card", "template": "from_url", "entity": "light.a"},
                    {"type": "vertical-stack", "cards": [{"type": "custom:button-card", "template": "nested_url", "entity": "light.a"}]},
                    {"type": "custom:button-card", "template": "local", "entity": "light.a"},
                    {"type": "custom:button-card", "entity": "light.a"}
                ]}]
            }""")
            val cards = LovelaceParser.parseDashboard(raw).views[0].cards
            for (c in listOf(cards[0], cards[1].childCards[0])) {
                assertEquals(CardRoute.ISLAND, c.compat.route)
                val why = c.compat.reasons.single()
                assertTrue(why, "button_card_templates_url" in why)
                // Never leaks the template name or URL.
                assertFalse(why, "from_url" in why || "nested_url" in why || ".yaml" in why)
            }
            assertEquals(CardRoute.NATIVE, cards[2].compat.route)
            assertEquals(CardRoute.NATIVE, cards[3].compat.route)
            // On a picture-elements card too, in a conditional or not, where the whole view goes to Home Assistant's page.
            val element = """{"type": "custom:button-card", "template": "from_url", "style": {"left": "50%", "top": "50%", "width": "20%"}}"""
            for (el in listOf(element, """{"type": "conditional", "conditions": [], "elements": [$element]}""")) {
                raw.put("views", JSONArray("""[{"cards": [{"type": "picture-elements", "image": "/local/plan.png", "elements": [$el]}]}]"""))
                val view = WebFallback.viewReason(LovelaceParser.parseDashboard(raw).views[0]).orEmpty()
                assertTrue(view, view.startsWith("a `custom:button-card` on a picture-elements card (change this and Vitro draws it: ") && "button_card_templates_url" in view)
            }
        }
        // Blank or empty button_card_templates_url doesn't claim templates come from a URL.
        for (emptyUrl in listOf("\"\"", "[]", "[\"\"]")) {
            val raw = JSONObject("""{
                "button_card_templates_url": $emptyUrl,
                "views": [{"cards": [{"type": "custom:button-card", "template": "missing", "entity": "light.a"}]}]
            }""")
            val why = LovelaceParser.parseDashboard(raw).views[0].cards[0].compat.reasons.single()
            assertTrue(why, "button_card_templates" in why)
            assertFalse(why, "button_card_templates_url" in why)
        }
    }

    // ---- Template loops: button-card merges a card's templates, then each nested card merges its own. A nested card
    // whose config is one of its enclosing cards' again would nest without end: it keeps its `template:` (an island
    // shows button-card's own answer) and the dashboard still parses.

    private fun dashboard(templates: String, vararg cards: String): JSONObject =
        JSONObject("""{"button_card_templates": $templates, "views": [{"cards": [${cards.joinToString(",")}]}]}""")

    /** The config of the card in [card]'s `custom_fields.<field>.card`. */
    private fun fieldCard(card: JSONObject, field: String): JSONObject =
        card.getJSONObject("custom_fields").getJSONObject(field).getJSONObject("card")

    /** The nested cards from [card] down through [fields], outermost first. */
    private fun chain(card: JSONObject, vararg fields: String): List<JSONObject> {
        val out = arrayListOf(card)
        for (f in fields) out += fieldCard(out.last(), f)
        return out
    }

    @Test
    fun aTemplateWhoseCardUsesItselfStopsWhereTheCardRepeats() {
        val parsed = LovelaceParser.parseDashboard(dashboard(
            """{"a": {"name": "A", "custom_fields": {"x": {"card": {"type": "custom:button-card", "template": "a"}}}}}""",
            """{"type": "custom:button-card", "template": "a", "entity": "light.a"}""",
            """{"type": "markdown", "content": "still here"}""",
        ))
        // The whole dashboard parses.
        assertEquals("markdown", parsed.views[0].cards[1].type)
        val (outer, inner, again) = chain(parsed.views[0].cards[0].raw, "x", "x")
        assertEquals("A", outer.getString("name"))
        assertEquals("light.a", outer.getString("entity"))
        // The nested card isn't the outer one (no entity), so it merges `a` too; the card that brings is itself again.
        assertFalse(inner.has("template"))
        assertEquals("A", inner.getString("name"))
        assertEquals("a", again.getString("template"))
        assertFalse(again.has("custom_fields"))
    }

    @Test
    fun twoTemplatesNestingEachOthersCardsStopWhereACardRepeats() {
        val parsed = LovelaceParser.parseDashboard(dashboard(
            """{"a": {"name": "A", "custom_fields": {"x": {"card": {"type": "custom:button-card", "template": "b"}}}},
                "b": {"name": "B", "custom_fields": {"y": {"card": {"type": "custom:button-card", "template": "a"}}}}}""",
            """{"type": "custom:button-card", "template": "a"}""",
        ))
        val outer = parsed.views[0].cards[0].raw
        assertEquals("A", outer.getString("name"))
        val b = fieldCard(outer, "x")
        assertFalse(b.has("template"))
        assertEquals("B", b.getString("name"))
        // b's card is the outer card's config exactly: it stays as written.
        val again = fieldCard(b, "y")
        assertEquals("a", again.getString("template"))
        assertFalse(again.has("name"))
    }

    @Test
    fun aLoopThroughAnInheritedTemplateStops() {
        // `a` inherits `b`, and `b`'s card names `a`: merging `a` brings b's card, which merges `a` again.
        val parsed = LovelaceParser.parseDashboard(dashboard(
            """{"a": {"template": "b", "name": "A"},
                "b": {"custom_fields": {"x": {"card": {"type": "custom:button-card", "template": "a"}}}}}""",
            """{"type": "custom:button-card", "template": "a", "entity": "light.a"}""",
            """{"type": "custom:button-card", "template": "a"}""",
        ))
        for (card in parsed.views[0].cards) {
            val outer = card.raw
            assertEquals("A", outer.getString("name"))
            // However deep it goes before repeating, it ends with a card left for the island.
            var c = outer
            var depth = 0
            while (!c.has("template")) { c = fieldCard(c, "x"); depth++ }
            assertEquals("a", c.getString("template"))
            assertTrue("$depth", depth in 1..2)
        }
    }

    @Test
    fun aCardTheUserNestsWithTheSameTemplateStillMerges() {
        // Not a loop: `tile` holds no card. The user wrote both cards, each naming `tile`.
        val outer = LovelaceParser.parseDashboard(dashboard(
            """{"tile": {"name": "T"}}""",
            """{"type": "custom:button-card", "template": "tile",
                "custom_fields": {"x": {"card": {"type": "custom:button-card", "template": "tile", "entity": "light.a"}}}}""",
        )).views[0].cards[0].raw
        assertEquals("T", outer.getString("name"))
        val inner = fieldCard(outer, "x")
        assertFalse(inner.toString(), inner.has("template"))
        assertEquals("T", inner.getString("name"))
        assertEquals("light.a", inner.getString("entity"))
    }

    @Test
    fun aNestedCardsOwnSettingsBeatItsTemplatesDefaults() {
        // As in button-card: the outer card's templates and its own config merge first, so the nested card's config
        // holds `name: Explicit` (from `outer`) and `template: child` (from the dashboard card); then the nested card
        // merges `child` under its own settings, which win.
        val outer = LovelaceParser.parseDashboard(dashboard(
            """{"outer": {"custom_fields": {"x": {"card": {"type": "custom:button-card", "name": "Explicit", "entity": "light.chosen"}}}},
                "child": {"name": "Default", "entity": "light.default", "icon": "mdi:star"}}""",
            """{"type": "custom:button-card", "template": "outer", "custom_fields": {"x": {"card": {"template": "child"}}}}""",
        )).views[0].cards[0].raw
        val inner = fieldCard(outer, "x")
        assertFalse(inner.has("template"))
        assertEquals("Explicit", inner.getString("name"))
        assertEquals("light.chosen", inner.getString("entity"))
        assertEquals("mdi:star", inner.getString("icon"))
    }

    @Test
    fun aCardInsideAStateEntryMergesItsTemplate() {
        val outer = LovelaceParser.parseDashboard(dashboard(
            """{"base": {"name": "B"}, "tile": {"name": "T"}}""",
            """{"type": "custom:button-card", "template": "base", "entity": "light.a",
                "state": [{"value": "on", "custom_fields": {"x": {"card": {"type": "custom:button-card", "template": "tile"}}}}]}""",
        )).views[0].cards[0].raw
        assertEquals("B", outer.getString("name"))
        val inState = fieldCard(outer.getJSONArray("state").getJSONObject(0), "x")
        assertFalse(inState.toString(), inState.has("template"))
        assertEquals("T", inState.getString("name"))
    }

    @Test
    fun theSameTemplateInSiblingCardsStillMergesInEach() {
        val cards = LovelaceParser.parseDashboard(dashboard(
            """{"tile": {"name": "T"},
                "row": {"custom_fields": {"l": {"card": {"type": "custom:button-card", "template": "tile"}}, "r": {"card": {"type": "custom:button-card", "template": "tile"}}}}}""",
            """{"type": "custom:button-card", "template": "row"}""",
            """{"type": "custom:button-card", "template": "tile"}""",
        )).views[0].cards
        for (f in listOf("l", "r")) {
            assertFalse(f, fieldCard(cards[0].raw, f).has("template"))
            assertEquals(f, "T", fieldCard(cards[0].raw, f).getString("name"))
        }
        assertEquals("T", cards[1].raw.getString("name"))
    }

    @Test
    fun mergeDeepFlattensOneListLevelAsConcatDoes() {
        val out = ButtonCardTemplates.mergeDeep(JSONObject("""{"a": [1], "o": {"x": 1}}"""), JSONObject("""{"a": [[2, 3], 4], "o": {"y": 2}}"""))
        assertEquals("[1,2,3,4]", out.getJSONArray("a").toString())
        assertEquals(1, out.getJSONObject("o").getInt("x"))
        assertEquals(2, out.getJSONObject("o").getInt("y"))
    }

    @Test
    fun aDisabledHoldStillReadsTimingButNotItsPayload() {
        val paths = ButtonCardJs.paths(JSONObject("""{
            "triggers_update": "[[[ return 'all' ]]]",
            "hold_action": {"action":"none", "repeat":"[[[ return 300 ]]]", "data":{"value":"[[[ return 1 ]]]"}},
            "icon_hold_action": {"action":"none", "repeat_limit":"[[[ return 2 ]]]"},
            "tap_action": {"action":"call-service", "data":{"triggers_update":"[[[ return 1 ]]]"}}
        }"""))
        assertEquals(listOf("hold_action.repeat", "icon_hold_action.repeat_limit", "tap_action.data.triggers_update"), paths)
    }

    @Test
    fun javascriptTemplatesAndTheirEscapes() {
        assertTrue(ButtonCardJs.isJs("[[[ return entity.state ]]]"))
        assertTrue(ButtonCardJs.isJs("  [[[\n  return 1;\n]]]  "))
        assertFalse(ButtonCardJs.isJs("[[[[ not js ]]]]"))
        assertFalse(ButtonCardJs.isJs("[[ two ]]"))
        assertEquals("[[[x]]]", ButtonCardJs.literal("[[[[x]]]]"))
        assertEquals("[[[[x]]]", ButtonCardJs.literal("[[[[x]]]"))
        val paths = ButtonCardJs.paths(JSONObject("""{"name": "[[[ return 1 ]]]", "styles": {"card": [{"color": "[[[ return 'red' ]]]"}]}, "variables": {"v": "[[[ return 2 ]]]"}}"""))
        assertEquals(listOf("name", "styles.card[0].color"), paths)
    }

    @Test
    fun stateEntriesMatchWithJavascriptComparisons() {
        val states = JSONArray("""[
            {"value": 5, "operator": "<", "name": "cold"},
            {"value": "15", "operator": "<", "name": "text"},
            {"value": "^1", "operator": "regex", "name": "re"},
            {"operator": "default", "name": "def"}
        ]""")
        assertEquals("cold", ButtonCardStates.match(states, state("4.5"))?.getString("name"))
        // "12" < "15" as text (both strings), after `5 < 12` failed as numbers.
        assertEquals("text", ButtonCardStates.match(states, state("12"))?.getString("name"))
        // "20" < "15" is false as text: JavaScript compares two strings by character.
        assertEquals("def", ButtonCardStates.match(states, state("20"))?.getString("name"))
        assertEquals("text", ButtonCardStates.match(states, state("100"))?.getString("name"))
        assertEquals("re", ButtonCardStates.match(states, state("18"))?.getString("name"))
        assertEquals("cold", ButtonCardStates.match(JSONArray("""[{"value": 7, "name": "cold"}]"""), state("7.0"))?.getString("name"))
        // `value: true` never equals "on" (Number("on") is NaN), as in the browser.
        assertNull(ButtonCardStates.match(JSONArray("""[{"value": true}]"""), state("on")))
        assertNull(ButtonCardStates.match(states, null))
    }

    @Test
    fun stylesDropWhatTheBrowserDrops() {
        val decls = ButtonCardCss.declarations(JSONArray("""[{"padding": "0;"}, {"border": "1px solid red; /*x*/"}, {"color": "red !important"}, {"font-size": 14}, {"color": null}, {"margin": "4px;;"}, {"width": "1px; color: red"}, {"height": "{"}]"""))!!
        // lit's styleMap writes the first render as the `style` attribute's text (`padding:0;;`), where a value that ends
        // in `;` is a whole declaration: `padding: 0;` and the border apply (v7.1.1's bundle, read). The null removes the
        // color; 14 is "14" (invalid for font-size, but a declaration all the same). A value that goes on past its `;`
        // isn't applied here ([ButtonCardCss.spills] sends it to an island), and a brace is a value the browser rejects.
        assertEquals(listOf("padding", "border", "font-size", "margin"), decls.map { it.name })
        assertEquals(listOf("0", "1px solid red", "14", "4px"), decls.map { it.value })
        assertTrue(ButtonCardCss.spills(JSONArray("""[{"width": "1px; color: red"}]""")))
        assertFalse(ButtonCardCss.spills(JSONArray("""[{"width": "24px;"}, {"background": "url('a;b')"}, {"color": "[[[ return 'a;b' ]]]"}]""")))
        assertNull(ButtonCardCss.declarations(JSONObject("""{"color": "red"}""")))
        // A comment goes, but a quoted `/*` is text, not a comment (the font names stay whole); a comment after
        // `!important` doesn't hide it.
        val quoted = ButtonCardCss.declarations(JSONArray("""[{"font-family": "'a/*b', 'c*/d'"}, {"color": "red /* note */"}, {"width": "10px !important /* x */"}]"""))!!
        assertEquals(listOf("'a/*b', 'c*/d'", "red", "10px"), quoted.map { it.value })
        assertEquals(listOf(false, false, true), quoted.map { it.important })
        assertEquals(0xFFFF0000.toInt(), ButtonCardCss.color("red"))
        assertEquals(0xFF808080.toInt(), ButtonCardCss.color("grey"))
    }

    @Test
    fun exactKeysMergeBeforeLitUpdatesEachCssPropertyInOrder() {
        val base = JSONObject("""{"styles":{"name":[{"backgroundColor":"red"},{"background-color":"blue"},{"backgroundColor":"green"},
            {"--Ink":"red","--ink":"blue"},{"Height":"50px"},{"width":"1px"},{"padding":"0"},{"margin":"1px"}],
            "custom_fields":{"f":[{"height":"20px"},{"color":"green"}]}}}""")
        val state = JSONObject("""{"styles":{"name":[{"padding":null},{"margin":""},{"backgroundColor":"black"}],
            "custom_fields":{"f":[{"height":null}]}}}""")
        val name = ButtonCardCss.part(base, state, "name")
        assertEquals("blue", name["background-color"]?.value)
        assertEquals("red", name["--Ink"]?.value)
        assertEquals("blue", name["--ink"]?.value)
        assertEquals("1px", name["width"]?.value)
        assertFalse("height" in name || "padding" in name || "margin" in name)
        assertEquals(setOf("color"), ButtonCardCss.part(base, state, "custom_fields", "f").keys)
        fun changed(value: String) = ButtonCardCss.part(base, JSONObject("""{"styles":{"name":[{"background-color":$value}]}}"""), "name")
        assertEquals("green", changed("null")["background-color"]?.value)
        assertEquals("green", changed("\"red)\"")["background-color"]?.value)
        assertFalse("background-color" in changed("\"\""))
        for (replacement in listOf("null", "false", "\"\"", "\"word\"")) {
            val look = JSONObject("""{"styles":{"custom_fields":{"f":$replacement}}}""")
            assertTrue(ButtonCardCss.part(base, look, "custom_fields", "f").isEmpty())
        }
    }

    @Test
    fun theGridSheetCascadesByCssSpecificity() {
        val vertical = ButtonCardSheet.resolve(setOf("vertical", "no-state", "no-label"))
        assertEquals(listOf(listOf("i"), listOf("n"), listOf("s"), listOf("l")), vertical.areas)
        val noIcon = ButtonCardSheet.resolve(setOf("vertical", "no-icon", "no-label"))
        assertEquals(listOf(listOf("n"), listOf("s")), noIcon.areas)
        assertEquals("end", noIcon.items["name"]?.get("align-self"))
        assertEquals("start", noIcon.items["state"]?.get("align-self"))
        // The later, equally specific rule wins: icon_name_state2nd's state is `start`, not `center`.
        assertEquals("start", ButtonCardSheet.resolve(setOf("icon_name_state2nd")).items["state"]?.get("align-self"))
        assertEquals(listOf(40f, 0f), ButtonCardSheet.resolve(setOf("icon_label")).columns.map { it.fixed?.value ?: 0f })
        assertEquals("8px", ButtonCardSheet.resolve(setOf("vertical", "section", "no-state", "no-label")).items["name"]?.get("margin-top"))
        assertNull(CssGridSpec.areas("\"a b\" \"c\""))
        assertNull(CssGridSpec.areas("\"a b a\""))
        assertEquals(3, CssGridSpec.tracks("repeat(2, 1fr) 40px")?.size)
        // More tracks than the native grid takes, or a count past Int, is a grid Vitro doesn't draw.
        assertNull(CssGridSpec.tracks("repeat(25, 1fr)"))
        assertNull(CssGridSpec.tracks("repeat(99999999999, 1fr)"))
    }

    @Test
    fun buttonCardsWithoutJavascriptAreNative() {
        val native = card("""{"type": "custom:button-card", "entity": "light.a", "show_state": true, "layout": "icon_name",
            "color_type": "card", "size": "30px", "aspect_ratio": "1/1",
            "styles": {"card": [{"height": "80px"}, {"border-radius": "10px"}, {"border": "solid 1px rgba(57,128,228,0.4)"}, {"cursor": "pointer"}],
                       "name": [{"font-size": "14px"}, {"justify-self": "start"}, {"padding-left": "10px"}],
                       "icon": [{"color": "var(--accent-color)"}], "img_cell": [{"border-radius": "50%"}, {"width": "42px"}],
                       "custom_fields": {"t": [{"font-size": "12px"}]}},
            "custom_fields": {"t": "22°"},
            "state": [{"value": "on", "color": "rgb(255, 0, 0)", "styles": {"name": [{"color": "white"}]}}],
            "tap_action": {"action": "call-service", "service": "light.toggle", "data": {"entity_id": "entity"}},
            "hold_action": {"action": "more-info"}, "lock": {"enabled": true, "unlock": "hold"}, "tooltip": "hi"}""")
        assertEquals(card("{}").type, "entities")
        val v = native.compat
        assertEquals(v.reasons.toString(), CardRoute.NATIVE, v.route)
        assertTrue(v.notes.any { "tooltip" in it })
    }

    @Test
    fun javascriptCardsHtmlAndUndrawnStylesGoToAnIsland() {
        fun reasons(json: String) = card(json).compat.also { assertEquals(CardRoute.ISLAND, it.route) }.reasons.joinToString()
        assertTrue("JavaScript" in reasons("""{"type": "custom:button-card", "name": "[[[ return 'x' ]]]"}"""))
        assertTrue("holds a card" in reasons("""{"type": "custom:button-card", "custom_fields": {"g": {"card": {"type": "tile"}}}}"""))
        assertTrue("HTML" in reasons("""{"type": "custom:button-card", "name": "Line<br>two"}"""))
        assertTrue("filter" in reasons("""{"type": "custom:button-card", "styles": {"card": [{"filter": "blur(2px)"}]}}"""))
        assertTrue("`border` to a value" in reasons("""{"type": "custom:button-card", "styles": {"card": [{"border": "1px dashed red"}]}}"""))
        assertTrue("spinner" in reasons("""{"type": "custom:button-card", "spinner": true}"""))
        assertTrue("layout" in reasons("""{"type": "custom:button-card", "layout": "sideways"}"""))
        // The option, not its value: the action type is the dashboard's text.
        val action = reasons("""{"type": "custom:button-card", "tap_action": {"action": "fire-dom-event"}}""")
        assertTrue(action, "`tap_action` has an action type" in action && "fire-dom-event" !in action)
        assertTrue("force_eval" in reasons("""{"type": "custom:button-card", "variables": {"v": {"value": 1, "force_eval": true}}}"""))
        assertTrue("after its `;`" in reasons("""{"type": "custom:button-card", "styles": {"icon": [{"width": "24px; color: red"}]}}"""))
        // A value the browser rejects is dropped natively too, and `variables` without JavaScript reading them is ignored.
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:button-card", "variables": {"v": "[[[ return 1 ]]]"}, "styles": {"card": [{"padding": "0;"}]}}""").compat.route)
        // `operator: null` in a state entry falls back to equality in button-card and stays native.
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "operator": null, "color": "yellow"}]}""").compat.route)
    }

    @Test
    fun aTimerCountdownGoesToAnIsland() {
        // button-card counts a timer down every second (its time remaining, "(Paused)" while paused), which the native
        // card doesn't draw: with `show_state` on a timer the island draws it.
        val timer = card("""{"type": "custom:button-card", "entity": "timer.laundry", "show_state": true}""").compat
        assertEquals(CardRoute.ISLAND, timer.route)
        assertTrue(timer.reasons.single(), "timer" in timer.reasons.single())
        // `show_state` as button-card reads it (JavaScript truthiness): the string "0" is on, as the site checker has it.
        assertEquals(CardRoute.ISLAND, card("""{"type": "custom:button-card", "entity": "timer.laundry", "show_state": "0"}""").compat.route)
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:button-card", "entity": "timer.laundry", "show_state": 0}""").compat.route)
        // No state shown, a state_display of its own, or another domain: native as before.
        for (json in listOf(
            """{"type": "custom:button-card", "entity": "timer.laundry"}""",
            """{"type": "custom:button-card", "entity": "timer.laundry", "show_state": true, "state_display": "Running"}""",
            """{"type": "custom:button-card", "entity": "light.timer", "show_state": true}""",
        )) assertEquals(json, CardRoute.NATIVE, card(json).compat.route)
    }

    @Test
    fun diagnosticsNameOptionsNeverValues() {
        // A signed address hidden by a CSS escape (`u\72l(` is `url(`) and a bare address in `layout` both go to an
        // island, and neither the address nor its signature reaches a reason (logcat, the HUD).
        val escaped = card("""{"type": "custom:button-card", "styles": {"card": [{"background-image": "u\\72l(/img?sig=SECRET1)"}]}}""").compat
        assertEquals(CardRoute.ISLAND, escaped.route)
        val bare = card("""{"type": "custom:button-card", "layout": "https://example.invalid/x?sig=SECRET2"}""").compat
        assertEquals(CardRoute.ISLAND, bare.route)
        val js = card("""{"type": "custom:button-card", "custom_fields": {"SECRET3": "[[[ return 'x' ]]]"}, "x_SECRET4": "[[[ return 1 ]]]"}""").compat
        val swipe = card("""{"type": "custom:swipe-card", "parameters": {"pagination": {"type": "SECRET5"}, "SECRET6": 1}, "cards": [{"type": "custom:button-card"}]}""").compat
        for (v in listOf(escaped, bare, js, swipe)) {
            assertTrue(v.reasons.isNotEmpty())
            val text = (v.reasons + v.notes).joinToString()
            assertFalse(text, Regex("SECRET|sig=|https?:|72l").containsMatchIn(text))
        }
        assertTrue(escaped.reasons.single(), "`background-image`" in escaped.reasons.single())
        assertTrue(bare.reasons.single(), "`layout:`" in bare.reasons.single())
    }

    @Test
    fun theOtherFastPathsRoute() {
        assertEquals(CardRoute.NATIVE, card("""{"type": "entity-button", "entity": "light.a"}""").compat.route)
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:mushroom-empty-card"}""").compat.route)
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:weather-card", "entity": "weather.home"}""").compat.route)
        assertEquals(CardRoute.ISLAND, card("""{"type": "custom:weather-card"}""").compat.route)
        val swipe = card("""{"type": "custom:swipe-card", "parameters": {"pagination": {"type": "bullets"}, "slidesPerView": 2, "loop": true},
            "cards": [{"type": "custom:button-card"}, {"type": "custom:button-card"}]}""")
        assertEquals(swipe.compat.reasons.toString(), CardRoute.NATIVE, swipe.compat.route)
        assertEquals(2, swipe.childCards.size)
        assertTrue("custom:swipe-card" in CardRouter.CONTAINER_TYPES)
        assertEquals(CardRoute.ISLAND, card("""{"type": "custom:swipe-card", "parameters": {"effect": "cube"}, "cards": [{"type": "custom:button-card"}]}""").compat.route)
        fun route(parameters: String) = card("""{"type": "custom:swipe-card", "parameters": $parameters, "cards": [{"type": "custom:button-card"}]}""").compat.route
        for (p in listOf("""{"spaceBetween": 10}""", """{"spaceBetween": "10%"}""", """{"spaceBetween": " 2.5% "}""", """{"pagination": {"hideOnClick": false}}""",
            """{"autoplay": {"delay": "2000", "enabled": false, "disableOnInteraction": false, "reverseDirection": true, "stopOnLastSlide": true, "waitForTransition": false}}""",
        )) assertEquals(p, CardRoute.NATIVE, route(p))
        for (p in listOf("""{"spaceBetween": "10"}""", """{"spaceBetween": "10px"}""", """{"spaceBetween": "%"}""", """{"pagination": {"hideOnClick": true}}""",
            """{"autoplay": {"pauseOnMouseEnter": true}}""",
        )) assertEquals(p, CardRoute.ISLAND, route(p))
        // A built-in card inside keeps it native: the island would draw that card as a summary.
        assertEquals(CardRoute.NATIVE, card("""{"type": "custom:swipe-card", "parameters": {"effect": "cube"}, "cards": [{"type": "tile"}]}""").compat.route)
    }
}

/**
 * Local only: the engine's verdict for each card `tools/vitro-census/census.py --dump-cards` wrote (the island census,
 * docs/research/vitro-island-census.md). Reads `VITRO_CENSUS_CARDS` (JSON lines: id, the dashboard's
 * `button_card_templates`, the card) and writes `VITRO_CENSUS_OUT` (id, type, route, reasons). Skipped when unset.
 */
class CensusLocalTest {
    @Test
    fun verdictsForTheCensusCards() {
        val input = System.getenv("VITRO_CENSUS_CARDS")
        org.junit.Assume.assumeTrue("VITRO_CENSUS_CARDS not set", !input.isNullOrBlank())
        val out = java.io.File(System.getenv("VITRO_CENSUS_OUT") ?: error("VITRO_CENSUS_OUT not set"))
        out.bufferedWriter().use { w ->
            java.io.File(input!!).forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val o = JSONObject(line)
                val dash = JSONObject().put("button_card_templates", o.optJSONObject("templates") ?: JSONObject())
                    .put("views", JSONArray().put(JSONObject().put("cards", JSONArray().put(o.getJSONObject("card")))))
                val card = LovelaceParser.parseDashboard(dash).views[0].cards[0]
                val v = card.compat
                w.write(JSONObject().put("id", o.getString("id")).put("type", card.type)
                    .put("route", if (card.inIsland()) "ISLAND" else "NATIVE").put("reasons", JSONArray(v.reasons)).toString())
                w.newLine()
            }
        }
    }
}
