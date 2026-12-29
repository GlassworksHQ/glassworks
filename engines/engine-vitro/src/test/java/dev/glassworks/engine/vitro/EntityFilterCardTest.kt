/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityFilterCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native `entity-filter` card: `show_empty: false`, numeric/operator `state_filter`, other-entity `conditions`, and arbitrary inner `card` (#3351). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntityFilterCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) =
        store.putLocal(EntityState(id, state, attrs))

    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle() }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mount(cardJson: String, version: String? = null): Pair<VitroView, EntityFilterCardView> {
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[$cardJson]}]}""")), null)
        }
        val root = FrameLayout(activity)
        root.addView(vv, FrameLayout.LayoutParams(960, 600))
        activity.setContentView(root)
        idle()
        val ef = all(vv).filterIsInstance<EntityFilterCardView>().single()
        return vv to ef
    }

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))

    @Test
    fun showEmptyFalseHidesWhenNonePassAndReappearsWhenOneMatches() {
        put("light.a", "off", mapOf("friendly_name" to "Lamp A"))
        put("light.b", "off", mapOf("friendly_name" to "Lamp B"))
        val (_, ef) = mount(
            """{"type":"entity-filter","show_empty":false,"state_filter":["on"],"entities":["light.a","light.b"]}""",
        )
        assertEquals("hidden when empty with show_empty: false", View.GONE, ef.visibility)
        assertEquals("no inner card built while hidden", 0, ef.childCount)

        put("light.a", "on", mapOf("friendly_name" to "Lamp A"))
        idle()
        assertEquals("reappears when an entity passes", View.VISIBLE, ef.visibility)
        assertEquals(1, ef.childCount)
        assertTrue("inner card is EntitiesCardView", all(ef).any { it is EntitiesCardView })

        put("light.a", "off", mapOf("friendly_name" to "Lamp A"))
        idle()
        assertEquals("hides again when last passing entity leaves", View.GONE, ef.visibility)
        assertEquals(0, ef.childCount)

        // Horizontal vertical-stack-in-card sets collapseWhenEmpty = false so the slot stays VISIBLE (blank).
        ef.collapseWhenEmpty = false
        assertEquals(View.VISIBLE, ef.visibility)
        assertEquals(0, ef.childCount)
    }

    /** `hui-entity-filter-card.ts` filters every entry by its entity, whatever its `type` (#4072); one without an entity never shows. */
    @Test
    fun anEntryWithATypeIsFilteredByItsEntity() {
        put("light.a", "off", mapOf("friendly_name" to "Lamp A"))
        put("light.b", "on", mapOf("friendly_name" to "Lamp B"))
        put("light.c", "off", mapOf("friendly_name" to "Lamp C"))
        fun shown(v: View): List<String> = when {
            v.visibility != View.VISIBLE -> emptyList()
            v is ViewGroup && v.childCount > 0 -> (0 until v.childCount).flatMap { shown(v.getChildAt(it)) } + ((v as? EntityRowView)?.nameText?.toString()?.let(::listOf) ?: emptyList())
            v is EntityRowView -> listOf(v.nameText.toString())
            v is TextView -> listOf(v.text.toString())
            else -> emptyList()
        }
        for (more in listOf("", """, {"type":"button","entity":"light.c","name":"Button C"}""")) {
            put("light.a", "off", mapOf("friendly_name" to "Lamp A"))
            put("light.c", "off", mapOf("friendly_name" to "Lamp C"))
            val (_, ef) = mount(
                """{"type":"entity-filter","state_filter":["on"],"entities":[{"type":"divider"},{"type":"simple-entity","entity":"light.a"},{"type":"toggle-entity","entity":"light.b"}$more]}""",
            )
            fun names() = shown(ef).filter { it in setOf("Lamp A", "Lamp B", "Button C") }
            assertEquals(more, listOf("Lamp B"), names())
            put("light.a", "on", mapOf("friendly_name" to "Lamp A"))
            put("light.c", "on", mapOf("friendly_name" to "Lamp C"))
            idle()
            assertEquals(more, listOf("Lamp A", "Lamp B") + (if (more.isEmpty()) emptyList() else listOf("Button C")), names())
        }
    }

    @Test
    fun showEmptyTrueKeepsEmptyInnerCardVisible() {
        put("light.a", "off")
        val (_, ef) = mount(
            """{"type":"entity-filter","show_empty":true,"state_filter":["on"],"entities":["light.a"]}""",
        )
        assertEquals(View.VISIBLE, ef.visibility)
        assertEquals(1, ef.childCount)
        assertTrue(all(ef).any { it is EntitiesCardView })
    }

    @Test
    fun negativeZeroEqualsZeroForNumericBoundsButStringsStillCompareAsText() {
        val state = EntityState("sensor.power", "-0.0", emptyMap())
        fun matches(op: String, value: Any) = EntityFilterConfig.meets(state, JSONObject().put("operator", op).put("value", value))
        assertFalse(matches("<", 0))
        assertFalse(matches(">", 0))
        assertTrue(matches("<=", 0))
        assertTrue(matches(">=", 0))
        assertTrue(matches("<", "0"))
    }

    @Test
    fun stateFilterEvaluatesNumericEqualityAllOperatorsAttributesAndRegex() {
        val temp = EntityState("sensor.temp", "20", mapOf("battery" to 15, "tags" to listOf("indoor", "office")))
        val low = EntityState("sensor.low", "9", mapOf("battery" to 80))
        val nanState = EntityState("sensor.nan", "NaN", emptyMap())
        val textState = EntityState("sensor.mode", "kitchen_1", emptyMap())

        // Numeric equality: "20" == 20 == "20.0", while "NaN" stays text.
        assertTrue(EntityFilterConfig.meets(temp, 20))
        assertTrue(EntityFilterConfig.meets(temp, "20.0"))
        assertFalse(EntityFilterConfig.meets(temp, 25))
        assertTrue(EntityFilterConfig.meets(nanState, "NaN"))

        // !=
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"!=","value":25}""")))
        assertFalse(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"!=","value":20}""")))

        // Relational operators follow JavaScript: two strings compare lexicographically ("9" < "10" is false),
        // mixed string/number converts via Number ("9" < 10 is true), null converts to 0 (brightness: null < 50 is true),
        // and missing attribute (undefined -> NaN) is always false.
        assertFalse(EntityFilterConfig.meets(low, JSONObject("""{"operator":"<","value":"10"}""")))
        assertTrue(EntityFilterConfig.meets(low, JSONObject("""{"operator":">","value":"10"}""")))
        assertTrue(EntityFilterConfig.meets(low, JSONObject("""{"operator":"<","value":10}""")))
        assertFalse(EntityFilterConfig.meets(low, JSONObject("""{"operator":">","value":10}""")))
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":">=","value":20}""")))
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"<=","value":20}""")))
        assertFalse(EntityFilterConfig.meets(temp, JSONObject("""{"operator":">","value":20}""")))

        // Attribute filtering (present, explicit null, and missing).
        val offLight = EntityState("light.dim", "off", mapOf("brightness" to null))
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"<","attribute":"battery","value":20}""")))
        assertFalse(EntityFilterConfig.meets(low, JSONObject("""{"operator":"<","attribute":"battery","value":20}""")))
        assertTrue(EntityFilterConfig.meets(offLight, JSONObject("""{"operator":"<","attribute":"brightness","value":50}""")))
        assertFalse(EntityFilterConfig.meets(offLight, JSONObject("""{"operator":"<","attribute":"brightness","value":0}""")))
        assertTrue(EntityFilterConfig.meets(offLight, JSONObject("""{"operator":"<=","attribute":"brightness","value":0}""")))
        assertFalse(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"<","attribute":"battery","value":20}""")))

        // in / not in (array and substring).
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"in","value":[10,20,30]}""")))
        assertFalse(EntityFilterConfig.meets(low, JSONObject("""{"operator":"in","value":[10,20,30]}""")))
        assertTrue(EntityFilterConfig.meets(low, JSONObject("""{"operator":"not in","value":[10,20,30]}""")))
        assertTrue(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"in","value":"my_kitchen_1_sensor"}""")))

        // regex on state, JSON-serialized list attribute, missing ("undefined"), explicit null ("null"), and invalid regex.
        assertTrue(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","value":"^kitchen_\\d+$"}""")))
        assertTrue(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"regex","attribute":"tags","value":"office"}""")))
        assertTrue(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","attribute":"missing","value":"^undefined$"}""")))
        assertFalse(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","attribute":"missing","value":"^null$"}""")))
        assertTrue(EntityFilterConfig.meets(offLight, JSONObject("""{"operator":"regex","attribute":"brightness","value":"^null$"}""")))
        assertFalse(EntityFilterConfig.meets(offLight, JSONObject("""{"operator":"regex","attribute":"brightness","value":"^undefined$"}""")))
        assertFalse(EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","value":"[unclosed"}""")))

        // Regex patterns compile once (LRU cache) and nested quantifiers are detected and rejected.
        val uniquePattern = "^kitchen_cache_check_\\d+$"
        val compilesBefore = EntityFilterConfig.regexCompilesForTests
        EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","value":"$uniquePattern"}"""))
        EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","value":"$uniquePattern"}"""))
        EntityFilterConfig.meets(textState, JSONObject("""{"operator":"regex","value":"$uniquePattern"}"""))
        assertEquals("regex compiled only once across repeated evaluations", compilesBefore + 1, EntityFilterConfig.regexCompilesForTests)
        assertTrue(EntityFilterConfig.hasNestedQuantifier("(a+)+$"))
        assertTrue(EntityFilterConfig.hasNestedQuantifier("([a-z]*)*x"))
        assertTrue(EntityFilterConfig.hasNestedQuantifier("(foo|bar)+"))
        assertFalse(EntityFilterConfig.hasNestedQuantifier("^kitchen_\\d+$"))
        assertFalse(EntityFilterConfig.hasNestedQuantifier("(a|b)?x"))
        assertFalse(EntityFilterConfig.hasNestedQuantifier("^(on|off)$"))
        assertFalse(EntityFilterConfig.meets(EntityState("sensor.x", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!", emptyMap()), JSONObject("""{"operator":"regex","value":"(a+)+$"}""")))

        // Unknown / missing operator returns false.
        assertFalse(EntityFilterConfig.meets(temp, JSONObject("""{"operator":"approx","value":20}""")))
        assertFalse(EntityFilterConfig.meets(temp, JSONObject("""{"value":"20"}""")))
    }

    @Test
    fun perEntityFiltersOverrideCardLevelAndStripFilterKeysFromInnerCard() {
        put("sensor.a", "75", mapOf("friendly_name" to "High"))
        put("sensor.b", "10", mapOf("friendly_name" to "Low"))
        put("light.c", "on", mapOf("friendly_name" to "Lamp"))
        val raw = JSONObject(
            """{
                "type":"entity-filter",
                "state_filter":["on"],
                "entities":[
                    {"entity":"sensor.a","name":"High Sensor","state_filter":[{"operator":">","value":50}]},
                    {"entity":"sensor.b","name":"Low Sensor","conditions":[{"condition":"numeric_state","below":20}]},
                    "light.c"
                ]
            }""",
        )
        val inner = EntityFilterConfig.innerCard(LovelaceParser.parseCard(raw))
        val innerEntities = inner.raw.getJSONArray("entities")
        assertFalse("state_filter stripped from inner card", innerEntities.getJSONObject(0).has("state_filter"))
        assertFalse("conditions stripped from inner card", innerEntities.getJSONObject(1).has("conditions"))
        assertEquals("High Sensor", innerEntities.getJSONObject(0).getString("name"))

        val passing = EntityFilterConfig.passingEntities(raw, january = false, store::get)
        assertEquals(listOf("sensor.a", "sensor.b", "light.c"), passing.map { it.getString("entity") })
        assertTrue("filter keys stripped from passing entries", passing.none { it.has("state_filter") || it.has("conditions") })
    }

    @Test
    fun januaryFilterWaitsForAReadingAndAcceptsZero() {
        val json = """{"type":"entity-filter","show_empty":false,"entities":["sensor.a"],
            "conditions":[{"condition":"numeric_state","below":1}]}"""
        put("sensor.a", " ")
        assertEquals(View.VISIBLE, mount(json, "2026.12.3").second.visibility)
        val (_, filter) = mount(json, "2027.1.0")
        assertEquals(View.GONE, filter.visibility)
        put("sensor.a", "0")
        idle()
        assertEquals(View.VISIBLE, filter.visibility)
    }

    @Test
    fun conditionsReferencingOtherEntitiesAndEntityIdValuesUpdateLive() {
        put("light.porch", "on", mapOf("friendly_name" to "Porch"))
        put("sun.sun", "above_horizon")
        put("input_select.target", "off")
        put("sensor.temp", "24")
        put("input_number.limit", "25")

        // Condition referencing another entity (sun.sun) + entity-id operand (input_select.target) + entity-id numeric bound.
        val (_, ef) = mount(
            """{
                "type":"entity-filter",
                "show_empty":false,
                "entities":["light.porch"],
                "conditions":[
                    {"condition":"state","entity":"sun.sun","state":"below_horizon"},
                    {"condition":"state","state":"input_select.target"},
                    {"condition":"numeric_state","entity":"sensor.temp","above":"input_number.limit"}
                ]
            }""",
        )
        assertEquals("hidden until all other-entity conditions hold", View.GONE, ef.visibility)

        put("sun.sun", "below_horizon")
        idle()
        assertEquals("still hidden: target mode and limit don't match yet", View.GONE, ef.visibility)

        put("input_select.target", "on")
        idle()
        assertEquals("still hidden: temp 24 not above limit 25", View.GONE, ef.visibility)

        put("input_number.limit", "20")
        idle()
        assertEquals("appears once every referenced entity satisfies conditions", View.VISIBLE, ef.visibility)
        assertEquals(1, ef.childCount)

        // Changing the other entity back hides the card again.
        put("sun.sun", "above_horizon")
        idle()
        assertEquals(View.GONE, ef.visibility)
    }

    @Test
    fun arbitraryInnerCardRendersGlanceAndUpdatesOnStateChange() {
        put("light.a", "on", mapOf("friendly_name" to "Desk"))
        put("light.b", "off", mapOf("friendly_name" to "Floor"))
        val (_, ef) = mount(
            """{
                "type":"entity-filter",
                "entities":["light.a","light.b"],
                "state_filter":["on"],
                "card":{"type":"glance","title":"On now","columns":2}
            }""",
        )
        assertEquals(View.VISIBLE, ef.visibility)
        val first = all(ef).filterIsInstance<GlanceCardView>().single()
        assertEquals("no EntitiesCardView built when card.type is glance", 0, all(ef).filterIsInstance<EntitiesCardView>().size)

        put("light.b", "on", mapOf("friendly_name" to "Floor"))
        idle()
        val second = all(ef).filterIsInstance<GlanceCardView>().single()
        assertTrue("inner GlanceCardView rebuilt when matching set changed", second !== first)
    }

    @Test
    fun stackInCardStripsRebuiltEntityFilterInnerCard() {
        put("light.a", "on", mapOf("friendly_name" to "Desk"))
        put("light.b", "off", mapOf("friendly_name" to "Floor"))
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(
                LovelaceParser.parseDashboard(
                    JSONObject(
                        """{"views":[{"cards":[{"type":"custom:stack-in-card","cards":[
                            {"type":"entity-filter","entities":["light.a","light.b"],"state_filter":["on"],"card":{"type":"glance"}}
                        ]}]}]}""",
                    ),
                ),
                null,
            )
        }
        val root = FrameLayout(activity)
        root.addView(vv, FrameLayout.LayoutParams(960, 600))
        activity.setContentView(root)
        idle()

        val stack = all(vv).filterIsInstance<StackInCardView>().single()
        val ef = all(stack).filterIsInstance<EntityFilterCardView>().single()
        val inner1 = all(ef).filterIsInstance<CardSurface>().first()
        assertTrue("initial inner card stripped by stack-in-card", inner1.seamless)

        put("light.b", "on", mapOf("friendly_name" to "Floor"))
        idle()
        val inner2 = all(ef).filterIsInstance<CardSurface>().first()
        assertTrue("rebuilt inner card is a new instance", inner2 !== inner1)
        assertTrue("rebuilt inner card also stripped by stack-in-card", inner2.seamless)
    }

    @Test
    fun detachedEntityFilterStopsListeningAndRefreshesOnReattach() {
        put("light.a", "off")
        put("sun.sun", "above_horizon")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        var builds = 0
        val cfg = card(
            """{"type":"entity-filter","show_empty":false,"entities":["light.a"],
                "conditions":[{"condition":"state","entity":"sun.sun","state":"below_horizon"},{"condition":"state","state":"on"}]}""",
        )
        val ef = EntityFilterCardView(ctx, cfg) { builds++; View(activity) }
        val root = FrameLayout(activity)
        root.addView(ef)
        activity.setContentView(root)
        idle()
        assertEquals(0, builds)

        // Detach and change both watched entities: detached card must not rebuild.
        root.removeView(ef)
        idle()
        put("light.a", "on")
        put("sun.sun", "below_horizon")
        idle()
        assertEquals("no rebuild while detached", 0, builds)

        // Re-attach: re-subscribes and catches up immediately.
        root.addView(ef)
        idle()
        assertEquals("rebuilt on re-attach", 1, builds)
        assertEquals(View.VISIBLE, ef.visibility)
    }

    @Test
    fun webFallbackRoutesEntityFilterInnerCardsAndOptions() {
        // Supported natively:
        assertNull(WebFallback.cardReason(card("""{"type":"entity-filter","show_empty":false,"entities":["light.a"],"state_filter":["on"]}""")))
        assertNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[20,{"operator":">","attribute":"battery","value":10}]}""")))
        assertNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a"],"conditions":[{"condition":"state","entity":"sun.sun","state":"below_horizon"},{"condition":"state","state":"input_select.mode"}]}""")))
        assertNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":[{"entity":"light.a","show_last_changed":true,"state_filter":["on"]}],"card":{"type":"glance","columns":2}}""")))
        assertNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a","light.b"],"state_filter":["on"],"card":{"type":"entities","title":"On","show_header_toggle":true}}""")))

        // Still routed to HA's frontend:
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a"],"state_filter":["on"],"card":{"type":"map"}}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a"],"state_filter":["on"],"card":{"type":"grid","cards":[{"type":"tile","entity":"light.a"}]}}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[{"operator":"approx","value":20}]}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[{"operator":"regex","value":"(a+)+$"}]}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a"],"conditions":[{"condition":"screen","media_query":"(min-width: 500px)"}]}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type":"entity-filter","entities":["light.a"],"state_filter":["on"],"card":{"type":"glance","columns":0}}""")))
    }

    @Test
    fun plainEntitiesInnerCardTogglesRowVisibilityWithoutRebuildingAndCountsBuilds() {
        put("light.a", "on", mapOf("friendly_name" to "Desk", "brightness" to 120))
        put("light.b", "off", mapOf("friendly_name" to "Floor", "brightness" to 0))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        var builds = 0
        val cfg = card("""{"type":"entity-filter","entities":["light.a","light.b"],"state_filter":["on"]}""")
        val ef = EntityFilterCardView(ctx, cfg) { innerCfg ->
            builds++
            EntitiesCardView(ctx, innerCfg)
        }
        val root = FrameLayout(activity)
        root.addView(ef)
        activity.setContentView(root)
        idle()
        assertEquals("built once initially", 1, builds)
        val firstCard = ef.getChildAt(0) as EntitiesCardView

        // Non-matching attribute update: no rebuild.
        put("light.a", "on", mapOf("friendly_name" to "Desk", "brightness" to 200))
        idle()
        assertEquals("attribute change without match flip does not rebuild", 1, builds)
        assertTrue(ef.getChildAt(0) === firstCard)

        // Match flip: light.b turns on -> still 1 build, same EntitiesCardView instance kept.
        put("light.b", "on", mapOf("friendly_name" to "Floor", "brightness" to 255))
        idle()
        assertEquals("match flip toggles rows in place without rebuilding entities card", 1, builds)
        assertTrue(ef.getChildAt(0) === firstCard)

        // Match flip: light.a turns off while light.b stays on -> still 1 build, same instance.
        put("light.a", "off", mapOf("friendly_name" to "Desk", "brightness" to 0))
        idle()
        assertEquals("second match flip still reuses entities card", 1, builds)
        assertTrue(ef.getChildAt(0) === firstCard)
    }

    @Test
    fun innerEntitiesCardWithCardModMarginStillAppliesRowMaskAndUpdatesInPlace() {
        put("light.a", "on", mapOf("friendly_name" to "Lamp A"))
        put("light.b", "off", mapOf("friendly_name" to "Lamp B"))
        val (_, ef) = mount(
            """{
                "type":"entity-filter",
                "state_filter":["on"],
                "entities":["light.a","light.b"],
                "card":{
                    "type":"entities",
                    "card_mod":{"style":"ha-card { margin: 8px; }"}
                }
            }""",
        )
        // Outer child is MarginCardFrame wrapping the EntitiesCardView.
        assertFalse("wrapped in MarginCardFrame", ef.getChildAt(0) is EntitiesCardView)
        val entitiesCard = all(ef).filterIsInstance<EntitiesCardView>().single()
        val rowViews = all(entitiesCard).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>()
        assertEquals(2, rowViews.size)
        assertEquals("matching row is visible", View.VISIBLE, rowViews[0].visibility)
        assertEquals("non-matching row is hidden despite card_mod margin wrapper", View.GONE, rowViews[1].visibility)

        // Flip light.b on: updates in place, keeping the same EntitiesCardView instance.
        put("light.b", "on", mapOf("friendly_name" to "Lamp B"))
        idle()
        assertTrue("same EntitiesCardView retained across updates", all(ef).filterIsInstance<EntitiesCardView>().single() === entitiesCard)
        assertEquals(View.VISIBLE, rowViews[0].visibility)
        assertEquals(View.VISIBLE, rowViews[1].visibility)
    }

    @Test
    fun followsAllEntitiesWalksEntityFilterInnerCard() {
        val withAuto = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views":[{
                        "cards":[{
                            "type":"entity-filter",
                            "entities":["light.a"],
                            "state_filter":["on"],
                            "card":{"type":"custom:auto-entities","filter":{"include":[{"domain":"light"}]}}
                        }]
                    }]
                }""",
            ),
        ).views.single()
        assertTrue("auto-entities inside entity-filter must follow all entities", dev.glassworks.engine.vitro.model.CardRouter.followsAllEntities(withAuto))

        val plain = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"cards":[{"type":"entity-filter","entities":["light.a"],"state_filter":["on"]}]}]}"""),
        ).views.single()
        assertFalse(dev.glassworks.engine.vitro.model.CardRouter.followsAllEntities(plain))
    }

    @Test
    fun regexRejectsTextOver4096AndRoutesRepeatedAlternationToFrontend() {
        val exact = "x".repeat(4090) + "needle"
        assertEquals(4096, exact.length)
        assertTrue(
            "text at 4096 chars matches normally",
            EntityFilterConfig.meets(
                EntityState("sensor.log", "ok", mapOf("details" to exact)),
                JSONObject("""{"operator":"regex","attribute":"details","value":"needle$"}"""),
            ),
        )
        val overLimit = "needle" + "x".repeat(4091)
        assertEquals(4097, overLimit.length)
        assertFalse(
            "text over 4096 chars counts as no match (does not silently match a truncated prefix)",
            EntityFilterConfig.meets(
                EntityState("sensor.log", "ok", mapOf("details" to overLimit)),
                JSONObject("""{"operator":"regex","attribute":"details","value":"^needle"}"""),
            ),
        )

        // Alternation inside a repeated group is flagged as unsafe and routed to HA's frontend.
        assertTrue(EntityFilterConfig.hasNestedQuantifier("(a|aa)+$"))
        val unsafeCard = LovelaceParser.parseCard(
            JSONObject("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[{"operator":"regex","value":"(a|aa)+$"}]}"""),
        )
        assertNotNull(WebFallback.cardReason(unsafeCard))
        assertFalse(
            EntityFilterConfig.meets(
                EntityState("sensor.evil", "a".repeat(38) + "!", emptyMap()),
                JSONObject("""{"operator":"regex","value":"(a|aa)+$"}"""),
            ),
        )

        // Non-repeating `?` and plain alternations stay safe and native.
        assertFalse(EntityFilterConfig.hasNestedQuantifier("(a|b)?x"))
        assertFalse(EntityFilterConfig.hasNestedQuantifier("^(on|off)$"))
        val optAlt = LovelaceParser.parseCard(
            JSONObject("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[{"operator":"regex","value":"(a|b)?x"}]}"""),
        )
        val plainAlt = LovelaceParser.parseCard(
            JSONObject("""{"type":"entity-filter","entities":["sensor.a"],"state_filter":[{"operator":"regex","value":"^(on|off)$"}]}"""),
        )
        assertNull(WebFallback.cardReason(optAlt))
        assertNull(WebFallback.cardReason(plainAlt))
        assertTrue(EntityFilterConfig.meets(EntityState("sensor.a", "ax", emptyMap()), JSONObject("""{"operator":"regex","value":"(a|b)?x"}""")))
        assertTrue(EntityFilterConfig.meets(EntityState("sensor.a", "on", emptyMap()), JSONObject("""{"operator":"regex","value":"^(on|off)$"}""")))
    }
}
