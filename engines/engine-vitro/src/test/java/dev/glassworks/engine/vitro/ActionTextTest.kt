/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.actionOr
import java.time.Duration
import dev.glassworks.engine.vitro.ui.VitroAccess
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An action with no `action` in it, a map or a text (`tap_action: toggle`): it replaces the card's default, and HA's
 * handleAction finds nothing to run (frontend 20261125.5, #3680).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
        putLocal(EntityState("sensor.a", "21", emptyMap()))
        putLocal(EntityState("weather.a", "sunny", mapOf("temperature" to 21)))
    }
    private val events = ArrayList<String>()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The card on screen, its events going to [events]. */
    private fun shown(json: String): View {
        val session = testSession(store = store, openMoreInfo = { events += "more-info" }, navigate = { events += "navigate" }, showToast = { events += "toast" },
            callService = { domain, service, _, _ -> events += "$domain.$service" })
        val card = LovelaceParser.parseCard(JSONObject(json))
        val host = object : CardHost {
            override fun stateForBuild(card: CardConfig) = card.entity?.let { store[it] }
            override fun adoptIsland(key: String): WebIslandCardView.Island? = null
            override fun island(b: CardBuild): View = error("an island")
            override fun verticalStack(b: CardBuild): View = error("a stack")
            override fun horizontalStack(b: CardBuild): View = error("a stack")
            override fun grid(b: CardBuild): View = error("a grid")
            override fun conditional(b: CardBuild): View = error("a conditional card")
        }
        val build = requireNotNull(CardSpecs[card.type]?.build) { card.type }
        val v = CardBuild(testContext(activity, store, session = session), card, activity, false, null, { View(activity) }, host).build()
        activity.setContentView(v)
        shadowOf(Looper.getMainLooper()).idle()
        return v
    }

    /** What a tap on each of the card's controls runs, alone: no hold, and no other control's tap. */
    private fun taps(json: String): List<List<String>> = all(shown(json)).filter { it.isClickable && VitroAccess.isControl(it) }.map {
        events.clear()
        it.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        events.toList()
    }

    /** Presses and long presses everything the card has to press; what ran. */
    private fun pressed(json: String): List<String> {
        val v = shown(json)
        events.clear()
        for (target in all(v).filter { it.isClickable }) {
            target.performClick()
            target.performLongClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        }
        return events.toList()
    }

    private val cards = listOf(
        """"type": "button", "entity": "light.a"""",
        """"type": "tile", "entity": "light.a"""",
        """"type": "gauge", "entity": "sensor.a"""",
        """"type": "entity", "entity": "sensor.a"""",
        """"type": "weather-forecast", "entity": "weather.a"""",
        """"type": "picture-entity", "entity": "light.a", "image": "/local/a.png"""",
        """"type": "picture-glance", "entity": "light.a", "image": "/local/a.png", "entities": []""",
    )

    @Test
    fun anActionWithNothingToRunReplacesTheDefault() {
        for (card in cards) {
            assertTrue("$card has a default", pressed("{$card}").isNotEmpty())
            for (action in listOf("\"toggle\"", "\"more-info\"", "{}")) {
                val icon = if ("tile" in card) """, "icon_tap_action": $action""" else ""
                assertEquals("$card $action", emptyList<String>(), pressed("""{$card, "tap_action": $action, "hold_action": $action$icon}"""))
            }
        }
    }

    @Test
    fun soDoesOneOnARowAnItemAndAnElement() {
        fun entity(action: String) = """{"entity": "sensor.a", "tap_action": $action, "hold_action": $action}"""
        for (action in listOf("\"toggle\"", "{}")) {
            assertEquals(emptyList<String>(), pressed("""{"type": "entities", "entities": [${entity(action)}]}"""))
            assertEquals(emptyList<String>(), pressed("""{"type": "glance", "entities": [${entity(action)}]}"""))
            assertEquals(emptyList<String>(), pressed("""{"type": "picture-elements", "image": "/local/a.png", "elements": [
                {"type": "state-label", "entity": "sensor.a", "tap_action": $action, "hold_action": $action, "style": {"left": "50%", "top": "50%"}}]}"""))
        }
    }

    @Test
    fun onlyAMissingActionTakesTheDefault() {
        fun action(json: String) = JSONObject(json).actionOr("tap_action", "toggle").action
        assertEquals("toggle", action("{}"))
        // The config is spread over the default: a blank key wins, and handleAction opens More Info for it (#3756).
        for (blank in listOf("""{"tap_action": null}""", """{"tap_action": ""}""")) assertEquals(blank, "more-info", action(blank))
        for (empty in listOf("""{"tap_action": {}}""", """{"tap_action": "toggle"}""", """{"tap_action": {"action": null}}""")) {
            assertEquals(empty, "", action(empty))
        }
        assertEquals("a text is a double tap that waits and runs nothing", "", ActionConfig.doubleTap(JSONObject("""{"double_tap_action": "toggle"}"""))?.action)
    }

    @Test
    fun aBlankTapNeverToggles() {
        for (card in listOf(
            """"type": "light", "entity": "light.a", "tap_action": null""",
            """"type": "button", "entity": "light.a", "tap_action": null""",
            """"type": "entities", "entities": [{"type": "button", "entity": "light.a", "name": "Lamp", "tap_action": null}]""",
            """"type": "picture-glance", "image": "/local/a.png", "entities": [{"entity": "light.a", "tap_action": null}]""",
        )) {
            // The light card's other control is its own More Info button.
            val controls = if ("\"light\"," in card) 2 else 1
            assertEquals(card, List(controls) { listOf("more-info") }, taps("{$card}"))
        }
    }

    @Test
    fun onlyAnOmittedTileIconActionMayUseTheDefaultCommand() {
        val defaults = mapOf(
            "button.gate" to "button.press", "input_button.bell" to "input_button.press",
            "scene.desk" to "scene.turn_on", "light.desk" to "light.turn_on", "switch.desk" to "switch.turn_on",
        )
        for ((entity, command) in defaults) {
            store.putLocal(EntityState(entity, "off", emptyMap()))
            val card = """{"type":"tile","entity":"$entity","tap_action":{"action":"none"}"""
            val missing = routedActionCard("$card}", CardTier.NATIVE_CORE)
            val blank = routedActionCard("""$card,"icon_tap_action":null}""", CardTier.NATIVE_CORE)
            assertEquals(entity, listOf(command), pressed(missing.raw.toString()))
            assertEquals(entity, listOf("more-info"), pressed(blank.raw.toString()))
        }
    }

    @Test
    fun aBubbleActionWithNothingToRunRunsNothing() {
        // Bubble 3.4.3 hands its actions to HA (tap-actions.js:249-279), which runs nothing for one without an `action`.
        for (action in listOf("{}", """{"action": null}""")) {
            val ran = pressed("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": "light.a",
                "tap_action": $action, "hold_action": $action, "button_action": {"tap_action": $action, "hold_action": $action}}""")
            assertEquals(action, emptyList<String>(), ran)
        }
    }

    @Test
    fun theNativeCardNeverSeesAnIgnoredKey() {
        // A gauge is named by `name`, else its entity; its `title` was never HA's (#3682).
        val gauge = LovelaceParser.parseCard(JSONObject("""{"type": "gauge", "entity": "sensor.a", "title": "Old", "min": 1}"""))
        assertNull(gauge.title)
        assertFalse(gauge.raw.has("title"))
        assertEquals(1, gauge.raw.getInt("min"))
    }

    @Test
    fun aCardModTemplateThatReadsConfigGetsItFromTheDashboardsOwnMap() {
        // card-mod gives its templates the card's whole config (src/patch/ha-card.ts:25-31), which the card keeps as `source`.
        val styles = listOf(
            "ha-card { color: red }", "ha-card { color: {{ config.title }} }", "{% include 'a.jinja' %}", "{% extends 'a.jinja' %}",
            "{% import 'a.jinja' as a with context %}", "{% import 'a.jinja' as a with\n  context %}",
        )
        for (style in styles) {
            val card = LovelaceParser.parseCard(JSONObject().put("type", "gauge").put("entity", "sensor.a").put("title", "Old")
                .put("card_mod", JSONObject().put("style", style)))
            assertFalse(style, card.raw.has("title"))
            assertEquals(style, "Old", card.source.getString("title"))
            assertEquals(style, emptyList<String>(), card.unsupportedOptions)
        }
    }
}
