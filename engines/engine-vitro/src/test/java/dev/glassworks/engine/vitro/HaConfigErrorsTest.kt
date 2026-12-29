/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.compat.VitroSupport
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The configs HA's cards refuse in `setConfig` (frontend 20261028.5), for which HA draws `hui-error-card`: Vitro draws
 * and sizes the same card, and an entities row whose `hui-*-row` refuses its config is that card as the row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaConfigErrorsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun view(card: String) = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"A","cards":[$card]}]}""")).views.single()

    private fun error(json: String): String? = HaConfigErrors.of(card(json))

    /** `tryCreateLovelaceElement` throws for a type HA has no card for; one Vitro just doesn't draw goes to HA's page. */
    @Test
    fun aTypeHaDoesNotKnowIsItsErrorCard() {
        for (type in listOf("divider", "constructor", "Tile")) {
            assertEquals("Unknown type encountered: $type", error("""{"type": "$type"}"""))
            assertNull(type, WebFallback.cardReason(card("""{"type": "vertical-stack", "cards": [{"type": "$type"}]}""")))
        }
        for (type in VitroSupport.HA_ONLY_CARD_TYPES) {
            assertNull(type, error("""{"type": "$type"}"""))
            assertEquals("the built-in `$type` card", WebFallback.cardReason(card("""{"type": "$type"}""")))
        }
        assertNull(error("""{"type": "custom:anything"}"""))
    }

    /** A release newer than our lists may have a card we don't know: HA's page shows it, or HA's own error. */
    @Test
    fun aNewerHomeAssistantMayHaveATypeWeDoNotKnow() {
        fun decided(card: String, version: String?) = NewerCards.decision(view(card), version?.let { JSONObject().put("version", it) })?.reason
        val stacked = """{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}, {"type": "heat-pump"}]}"""
        for (known in listOf("2026.10.4", "2026.12.0", "2026.12.3", "2026.12.0b1", "", null)) assertNull("$known", decided(stacked, known))
        for (newer in listOf("2027.1.0", "2027.1.0b0", "2028.3.1")) {
            assertEquals("the built-in `heat-pump` card", decided(stacked, newer))
            assertNull("a card we know", decided("""{"type": "tile", "entity": "light.a"}""", newer))
        }
        // What a closed pop-up holds isn't part of its view: the pop-up alone opens in HA's page.
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#k", "cards": [$stacked]}"""
        fun opened(version: String) = NewerCards.popUpReason(BubblePopUps.ownCards(card(popUp)), JSONObject().put("version", version))
        assertNull(decided(popUp, "2027.1.0"))
        assertEquals("the built-in `heat-pump` card", opened("2027.1.0"))
        assertNull("on 2026.12 it's an error card in the pop-up", opened("2026.12.3"))
    }

    @Test
    fun onlyOptionsTheServerDrawsNeedItsPage() {
        fun config(version: String) = JSONObject().put("version", version)
        val tile = """{"type":"tile","entity":"light.a","primary":[{"type":"text","text":"Desk"}]}"""
        val january = config("2027.1.0b0")
        for (json in listOf(
            """{"type":"grid","cards":[$tile]}""",
            """{"type":"tile","entity":"sensor.a","secondary":[]}""",
            """{"type":"tile","entity":"sensor.a","secondary":false}""",
            """{"type":"tile","entity":"sensor.a","primary":""}""",
            """{"type":"entities","entities":[{"entity":"sensor.a","secondary":[{"type":"state"}]}]}""",
            """{"type":"tile","entity":"light.a","name":"Lamp","state_content":"state","primary_typo":true}""",
            """{"type":"tile","entity":"light.a","secondary":null,"placeholder":true}""",
            """{"type":"entities","entities":[{"entity":"sensor.a","secondary_info":"last-changed"}]}""",
        )) {
            val parsed = view(json)
            assertNull(json, parsed.webFallback ?: NewerCards.decision(parsed, january))
        }
        val popUp = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#k","cards":[$tile]}"""
        assertNull(NewerCards.decision(view(popUp), january))
        val content = BubblePopUps.ownCards(card(popUp))
        assertNull(NewerCards.popUpReason(content, config("2026.12.3")))
        assertNull(NewerCards.popUpReason(content, january))
    }

    @Test fun januaryPlaceholdersStayNativeEvenBeforeTheOptionListIsRepinned() {
        val january = JSONObject().put("version", "2027.1.0b0")
        for (enabled in listOf(true, false)) {
            val json = """{"type":"empty-state","placeholder":$enabled}"""
            assertTrue(NativeOptions.cardReasons("empty-state", JSONObject(json)).isEmpty())
            val parsed = view(json)
            assertNull(parsed.webFallback)
            assertNull(NewerCards.decision(parsed, january))
            assertNull(NewerCards.popUpReason(listOf(card(json)), january))
        }
    }

    /** What Vitro draws from January on is native there, and stays on Home Assistant's page where that doesn't know it. */
    @Test
    fun januaryOptionsVitroDrawsAreNativeFromJanuaryOnly() {
        fun version(v: String) = JSONObject().put("version", v)
        for ((key, json) in listOf(
            "timer-progress" to """{"type":"tile","entity":"timer.a","features":[{"type":"toggle"},{"type":"timer-progress"}]}""",
            "time-set" to """{"type":"tile","entity":"datetime.a","features":[{"type":"time-set","time_format":"24"}]}""",
            "time-set" to """{"type":"tile","entity":"time.a","features":[{"type":"time-set"}]}""",
            "hidden_entities" to """{"type":"home-summary","summary":"climate","hidden_entities":["sensor.a"]}""",
            "hide_empty" to """{"type":"home-summary","summary":"alerts","hide_empty":true}""",
        )) {
            for (config in listOf(json, """{"type":"vertical-stack","cards":[$json]}""",
                """{"type":"conditional","conditions":[{"condition":"screen","media_query":"(min-width: 1px)"}],"card":$json}""",
                """{"type":"custom:auto-entities","card":{"type":"grid"},"card_param":"cards","filter":{"include":[{"domain":"timer","options":$json}]}}""")) {
                val parsed = view(config)
                assertNull(config, parsed.webFallback)
                for (v in listOf(version("2027.1.0b0"), version("2027.1.0.dev202612290223"), JSONObject())) {
                    assertNull("$v $config", NewerCards.decision(parsed, v))
                    assertNull(NewerCards.popUpReason(listOf(card(config)), v))
                }
                for (v in listOf("2026.10.4", "2026.11.3", "2026.12.4")) {
                    val reason = NewerCards.decision(parsed, version(v))?.reason
                    assertTrue("$v $config $reason", reason?.contains(key) == true)
                    assertTrue(NewerCards.popUpReason(listOf(card(config)), version(v))?.contains(key) == true)
                }
            }
        }
        // What the native views can't read still goes to Home Assistant, whatever the release.
        for (json in listOf(
            """{"type":"tile","entity":"datetime.a","features":[{"type":"time-set","time_format":"metric"}]}""",
            """{"type":"home-summary","summary":"climate","hidden_entities":"sensor.a"}""",
        )) assertNotNull(json, view(json).webFallback)
    }

    /** Frontend 20261223.0. Retire each case when its native renderer takes over. */
    @Test
    fun januaryCardsAndNestedOptionsAlreadyUseHomeAssistantsPage() {
        // The existing schema checks nested keys even before the server reports its version.
        for ((key, json) in listOf(
            "resource" to """{"type":"energy-devices-graph","resource":"water"}""",
            "show_untracked" to """{"type":"energy-sankey","show_untracked":false}""",
        )) {
            val reason = view(json).webFallback?.reason
            assertTrue("$key $reason", reason?.contains(key) == true)
        }
        val january = JSONObject().put("version", "2027.1.0")
        for (type in listOf(
            "energy-resource-graph", "energy-heat-graph", "energy-resource-sankey", "heat-sankey", "energy-resource-flow-sankey",
            "water-devices-graph", "water-devices-detail-graph", "gas-devices-graph", "gas-devices-detail-graph",
            "heat-devices-graph", "heat-devices-detail-graph",
        )) {
            val parsed = view("""{"type":"$type"}""")
            assertEquals(type, (parsed.webFallback ?: NewerCards.decision(parsed, january))?.cardType)
        }
    }

    @Test
    fun graphCardsRefuseNoEntitiesAsTheirSetConfigDoes() {
        // hui-history-graph-card and hui-statistics-graph-card at frontend 20261125.1 (#1037, #1038).
        for (type in listOf("history-graph", "statistics-graph")) {
            assertEquals("Entities need to be an array", error("""{"type": "$type"}"""))
            assertEquals("Entities need to be an array", error("""{"type": "$type", "entities": "sensor.a"}"""))
            assertEquals("You must include at least one entity", error("""{"type": "$type", "entities": []}"""))
            assertEquals("Object at position 0 is missing entity field", error("""{"type": "$type", "entities": [{"name": "x"}]}"""))
            assertNull(error("""{"type": "$type", "entities": ["sensor.a", {"entity": "sensor.b"}]}"""))
        }
        // The history graph checks each entity id; the statistics graph takes external statistic ids as they are.
        assertEquals("Invalid entity ID at position 0: sensor:energy", error("""{"type": "history-graph", "entities": ["sensor:energy"]}"""))
        assertNull(error("""{"type": "statistics-graph", "entities": ["sensor:energy"]}"""))
    }

    @Test
    fun eachCardRefusesWhatItsSetConfigRefuses() {
        val refused = listOf(
            """{"type": "alarm-panel"}""", """{"type": "alarm-panel", "entity": "light.x"}""",
            """{"type": "area"}""", """{"type": "area", "area": ""}""",
            """{"type": "calendar"}""", """{"type": "calendar", "entities": []}""",
            """{"type": "conditional", "conditions": [{"condition": "state", "entity": "switch.a", "state": "on"}]}""",
            """{"type": "conditional", "card": {"type": "markdown", "content": "x"}}""",
            """{"type": "entities"}""", """{"type": "entities", "entities": [{}]}""", """{"type": "entities", "entities": ["not an id"]}""",
            """{"type": "entity"}""", """{"type": "entity", "entity": "nodot"}""",
            """{"type": "entity-filter", "state_filter": ["on"]}""", """{"type": "entity-filter", "entities": [], "state_filter": ["on"]}""",
            """{"type": "entity-filter", "entities": ["light.a"]}""",
            """{"type": "gauge", "name": "Ink"}""", """{"type": "humidifier"}""", """{"type": "light"}""", """{"type": "light", "entity": "switch.a"}""",
            """{"type": "logbook"}""", """{"type": "logbook", "entities": []}""", """{"type": "markdown"}""", """{"type": "markdown", "content": ""}""",
            """{"type": "media-control"}""",
            """{"type": "picture"}""", """{"type": "picture-elements", "image": "/x.png"}""", """{"type": "picture-elements", "elements": []}""",
            """{"type": "picture-entity", "image": "/x.png"}""", """{"type": "picture-entity", "entity": "light.a"}""",
            """{"type": "picture-glance", "image": "/x.png"}""", """{"type": "picture-glance", "entities": ["light.a"]}""",
            """{"type": "sensor"}""", """{"type": "thermostat"}""", """{"type": "todo-list"}""", """{"type": "weather-forecast"}""",
            """{"type": "vertical-stack"}""", """{"type": "horizontal-stack"}""", """{"type": "grid"}""",
            """{"type": "custom:stack-in-card"}""", """{"type": "custom:auto-entities", "card": {"type": "entities"}}""",
            """{"type": "custom:bubble-card", "entity": "light.a"}""", """{"type": "custom:bubble-card", "card_type": "button"}""",
            """{"type": "iframe", "url": null}""", """{"type": "iframe", "url": "javascript:alert(1)"}""",
            """{"type": "statistic", "entity": "sensor.t", "stat_type": null, "period": {"rolling_window": {"duration": {"hours": 24}}}}""",
            """{"type": "alert", "entity": "light.a"}""",
            """{"type": "date", "time_zone": "Not/A_Zone"}""",
            """{"type": "entity-button"}""",
            """{"type": "plant-status", "entity": "sensor.a"}""",
            """{"type": "toggle-group", "entities": []}""",
            """{"type": "tile"}""",
            """{"type": "section"}""",
        )
        for (json in refused) assertNotNull(json, error(json))
        val accepted = listOf(
            """{"type": "entities", "entities": []}""", """{"type": "entities", "entities": ["light.a", {"type": "divider"}, {"entity": "light.b"}]}""",
            """{"type": "logbook", "entities": ["light.a"]}""", """{"type": "logbook", "target": {"area_id": "kitchen"}}""",
            """{"type": "picture-entity", "entity": "camera.door"}""", """{"type": "picture-glance", "image": "/x.png", "entities": []}""",
            """{"type": "vertical-stack", "cards": []}""", """{"type": "sensor", "entity": "sensor.t"}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "name"}""", """{"type": "custom:bubble-card", "card_type": "separator"}""",
            """{"type": "entity-filter", "entities": [{"entity": "light.a", "state_filter": ["on"]}]}""",
            // Mushroom renders nothing without an entity; it doesn't throw.
            """{"type": "custom:mushroom-light-card"}""",
        )
        for (json in accepted) assertNull(json, error(json))
    }

    @Test
    fun aRefusedCardIsSizedAsHasErrorCard() {
        val c = card("""{"type": "logbook", "entities": []}""")
        assertEquals(HaGridSize(6, 1), HaGridSize.of(c))
        assertEquals(1.0, HaCardSize.of(c), 0.0)
        // The config's own grid_options still apply on top, as hui-card's do.
        assertEquals(HaGridSize(12, 1), HaGridSize.of(card("""{"type": "gauge", "grid_options": {"columns": 12}}""")))
        // #3462: iframe and statistic configs rejected by setConfig weigh 1 (not 3 or 2), including inside a vertical stack.
        val badIframe = card("""{"type": "iframe", "url": null}""")
        assertEquals(1.0, HaCardSize.of(badIframe), 0.0)
        assertEquals(HaGridSize(6, 1), HaGridSize.of(badIframe))
        assertEquals(2.0, HaCardSize.of(card("""{"type": "vertical-stack", "cards": [{"type": "iframe", "url": null}, {"type": "heading", "heading": "Web"}]}""")), 0.0)
        val badStat = card("""{"type": "statistic", "entity": "sensor.t", "stat_type": null, "period": {"rolling_window": {"duration": {"hours": 24}}}}""")
        assertEquals(1.0, HaCardSize.of(badStat), 0.0)
        assertEquals(HaGridSize(6, 1), HaGridSize.of(badStat))
        assertEquals(2.0, HaCardSize.of(card("""{"type": "vertical-stack", "cards": [{"type": "statistic", "entity": "sensor.t", "stat_type": null, "period": {"rolling_window": {"duration": {"hours": 24}}}}, {"type": "heading", "heading": "Stats"}]}""")), 0.0)
    }

    /** Every card whose `setConfig` rejects a config reports it via `CardSpec.configError`, never only in `build` (#3462). */
    @Test
    fun noCardSpecBuildsHaErrorCardViewOutsideHaErrorCard() {
        val engine = dev.glassworks.testing.RepoFiles.modules.single { dev.glassworks.testing.RepoFiles.rel(it) == "engines/engine-vitro" }
        // SpecialRows.kt (invalid entity rows) and PictureElementsCard.kt (unfinished conditional elements) draw per-item error cards inside a valid outer card.
        val offenders = dev.glassworks.testing.RepoFiles.sources(atLeast = 100, inModules = listOf(engine)) {
            it.extension == "kt" && it.parentFile?.name == "cards" && it.name !in setOf("HaErrorCard.kt", "SpecialRows.kt", "PictureElementsCard.kt")
        }.filter { "HaErrorCardView" in KotlinComments.code(it.readText()) }
            .map { dev.glassworks.testing.RepoFiles.packagePath(it) }
        assertEquals(
            "Move card config checks into CardSpec.configError so HaCardSize, HaGridSize, and VitroCardBuilder agree",
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun aRowItsRowRefusesIsHasErrorCard() {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        fun errorCards(json: String): Int {
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            return all(EntitiesCardView(ctx, card(json))).count { it is HaErrorCardView }
        }
        assertEquals(1, errorCards("""{"type": "entities", "entities": [{"type": "weblink", "name": "Help"}]}"""))
        assertEquals(1, errorCards("""{"type": "entities", "entities": [{"type": "weblink", "name": "Help", "url": ""}]}"""))
        assertEquals(1, errorCards("""{"type": "entities", "entities": [{"type": "conditional", "row": {"entity": "light.a"}}]}"""))
        assertEquals(1, errorCards("""{"type": "entities", "entities": [{"type": "conditional", "conditions": [{"entity": "switch.a", "state": "on"}]}]}"""))
        assertTrue(errorCards("""{"type": "entities", "entities": [{"type": "weblink", "name": "Help", "url": "https://example.com"}]}""") == 0)
    }

    /** card-mod finds no `card_mod` in an error card's config: the refused card's padding left no room for the words. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aRefusedCardsOwnCardModIsNotOnItsErrorCard() {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject("""{"is_admin": true}""") },
        )
        val owner = VitroView(activity, ctx.store, 0xFF000000.toInt())
        fun drawn(json: String): Pair<Bitmap, List<String>> {
            val view = owner.buildCard(card(json), ctx, false)
            view.measure(View.MeasureSpec.makeMeasureSpec(372, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 372, 56)
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val words = all(view).filterIsInstance<TextView>().filter { it.isShown || it.height > 0 }.map { it.text.toString() }
            return Bitmap.createBitmap(372, 56, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) } to words
        }
        val (plain, words) = drawn("""{"type": "gauge", "name": "Ink"}""")
        assertEquals(listOf("Configuration error"), words)
        val css = "ha-card { background: #123456 !important; border: 1px solid red !important; padding: 12px !important; margin: 6px; opacity: 0.5; }"
        val (styled, same) = drawn("""{"type": "gauge", "name": "Ink", "card_mod": {"style": "$css"}}""")
        assertEquals(words, same)
        assertTrue("drawn as without its card_mod", plain.sameAs(styled))
    }
}
