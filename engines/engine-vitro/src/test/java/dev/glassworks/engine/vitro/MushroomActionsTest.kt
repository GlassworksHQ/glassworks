/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * What a tap, a hold and a double tap do on each Mushroom 5.3.0 card and chip Vitro draws, when the config leaves them
 * out: the card's `setConfig` (`src/utils/base-card.ts`, `src/cards/<card>/<card>.ts`, `src/cards/chips-card/chips/`),
 * then HA's `handleAction`, whose own default is More Info.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomActionsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val events = ArrayList<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(
            store,
            callService = { domain, service, data, _ -> events += "$domain.$service ${data?.opt("entity_id")}" },
            openMoreInfo = { events += "more-info $it" },
            showToast = { events += "toast" },
        ))
    }

    private fun put(entity: String, state: String, vararg attributes: Pair<String, Any?>) =
        store.putLocal(EntityState(entity, state, mapOf("friendly_name" to "Name") + attributes))

    /** The card its spec builds: a tile without controls, Mushroom's shell with them. */
    private fun build(json: String): View {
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
        return CardBuild(ctx, card, activity, false, null, { View(activity) }, host).build().also { idleMainLooper() }
    }

    private fun chip(fields: String) =
        (build("""{"type":"custom:mushroom-chips-card","chips":[{$fields}]}""") as ViewGroup).getChildAt(0)

    private fun View.tap() = apply { events.clear(); performClick(); idleMainLooper() }
    private fun View.hold() = apply { events.clear(); performLongClick(); idleMainLooper() }

    /** Every claimed card that takes the base card's or its own `setConfig`, with and without its controls. */
    private val cards = listOf(
        // setConfig: `tap_action: toggle`.
        Triple("light", "light.a", ""), Triple("light", "light.a", ""","show_brightness_control":true"""),
        Triple("fan", "fan.a", ""), Triple("fan", "fan.a", ""","show_percentage_control":true"""),
        Triple("cover", "cover.a", ""), Triple("cover", "cover.a", ""","show_buttons_control":true"""),
        Triple("climate", "climate.a", ""), Triple("climate", "climate.a", ""","show_temperature_control":true"""),
        Triple("humidifier", "humidifier.a", ""), Triple("humidifier", "humidifier.a", ""","show_target_humidity_control":true"""),
        // MushroomBaseCard's own: `tap_action: more-info`.
        Triple("entity", "light.a", ""), Triple("entity", "scene.a", ""), Triple("person", "person.a", ""),
        Triple("media-player", "media_player.a", ""), Triple("lock", "lock.a", ""), Triple("vacuum", "vacuum.a", ""),
        Triple("alarm-control-panel", "alarm_control_panel.a", ""), Triple("number", "number.a", ""), Triple("select", "select.a", ""),
    )
    private val toggles = mapOf(
        "light" to "light.turn_off light.a", "fan" to "fan.turn_off fan.a", "cover" to "cover.close_cover cover.a",
        "climate" to "climate.turn_off climate.a", "humidifier" to "humidifier.turn_off humidifier.a",
    )

    private fun putAll() {
        put("light.a", "on", "supported_color_modes" to listOf("brightness"), "brightness" to 128)
        put("fan.a", "on", "supported_features" to 1, "percentage" to 50)
        put("cover.a", "open", "supported_features" to 15, "current_position" to 50)
        put("climate.a", "heat", "hvac_modes" to listOf("off", "heat"), "temperature" to 20)
        put("humidifier.a", "on", "humidity" to 45)
        put("scene.a", "2026-12-21T10:00:00+00:00")
        put("person.a", "home")
        put("media_player.a", "playing")
        put("lock.a", "locked")
        put("vacuum.a", "docked")
        put("alarm_control_panel.a", "disarmed")
        put("number.a", "4", "min" to 0, "max" to 10)
        put("select.a", "one", "options" to listOf("one", "two"))
        idleMainLooper()
    }

    @Test fun aTapDoesWhatMushroomsCardDoesByDefault() {
        val wrong = cards.mapNotNull { (type, entity, options) ->
            putAll() // the one before may have switched it
            val want = toggles[type] ?: "more-info $entity"
            build("""{"type":"custom:mushroom-$type-card","entity":"$entity"$options}""").tap()
            if (events == listOf(want)) null else "$type $entity$options: $events, not $want"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun aHoldOpensMoreInfoOnEveryCard() {
        putAll()
        val wrong = cards.mapNotNull { (type, entity, options) ->
            build("""{"type":"custom:mushroom-$type-card","entity":"$entity"$options}""").hold()
            if (events == listOf("more-info $entity")) null else "$type $entity$options: $events"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun theIconHasNoActionOfItsOwn() {
        // mushroom-state-item has one action handler, the card's: a tap on a light's icon in an entity card opens More Info.
        putAll()
        val wrong = cards.mapNotNull { (type, entity, options) ->
            val view = build("""{"type":"custom:mushroom-$type-card","entity":"$entity"$options}""")
            val icon = when (view) {
                is TileCardView -> view.all().single { view.isIconView(it) }
                is MushroomShellCardView -> view.iconView
                else -> error(type)
            }
            if (icon.isClickable || icon.isLongClickable) "$type $entity$options" else null
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun View.all(): List<View> =
        listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    @Test fun aTemplateChipTogglesAndTheOthersOpenMoreInfo() {
        putAll()
        put("weather.a", "sunny")
        val template = chip(""""type":"template","entity":"light.a","content":"Desk"""")
        template.tap()
        assertEquals(listOf("light.turn_off light.a"), events)
        template.hold()
        assertEquals(listOf("more-info light.a"), events)
        for ((type, entity) in listOf("entity" to "light.a", "weather" to "weather.a")) {
            val view = chip(""""type":"$type","entity":"$entity"""")
            view.tap()
            assertEquals(type, listOf("more-info $entity"), events)
            // hasHold is false: a long press is a tap, as a click without a long-click listener is.
            assertFalse(type, view.isLongClickable)
        }
        // handleAction has nothing to open or toggle, and says so.
        for (fields in listOf(""""type":"action"""", """"type":"template","content":"Hello"""")) {
            chip(fields).tap()
            assertEquals(fields, listOf("toast"), events)
        }
    }

    @Test fun aHoldWithNoActionIsCaughtAndRunsNothing() {
        // hasAction: an object without an `action` is one, so the action handler takes the long press, never the tap.
        putAll()
        for (hold in listOf("{}", """{"action":""}""")) {
            val views = listOf("light" to "", "light" to ""","show_brightness_control":true""", "vacuum" to "").map { (type, options) ->
                build("""{"type":"custom:mushroom-$type-card","entity":"$type.a","hold_action":$hold$options}""")
            } + listOf("template", "light", "entity").map { chip(""""type":"$it","entity":"light.a","content":"Desk","hold_action":$hold""") }
            for ((i, view) in views.withIndex()) {
                assertTrue("$hold $i", view.isLongClickable)
                view.hold()
                assertEquals("$hold $i", emptyList<String>(), events)
            }
        }
    }

    @Test fun aCoverAndAValveOpenOnlyFromAStateHomeAssistantCountsAsOff() {
        // toggleEntity: `STATES_OFF.includes(state)` opens, anything else closes, whichever way it last moved.
        for (domain in listOf("cover", "valve")) {
            for ((state, service) in listOf("closed" to "open", "open" to "close", "opening" to "close", "closing" to "close", "unknown" to "close")) {
                put("$domain.a", state, "current_position" to if (state == "closed") 0 else 40)
                events.clear()
                ctx.toggleEntity("$domain.a")
                assertEquals("$domain $state", listOf("$domain.${service}_$domain $domain.a"), events)
            }
            events.clear()
            ctx.toggleEntity("$domain.gone")
            assertEquals("no state to go by", emptyList<String>(), events)
        }
    }

    @Test fun aConfiguredActionReplacesTheDefaultAndABlankOneIsHandleActionsOwn() {
        putAll()
        val configured = build("""{"type":"custom:mushroom-light-card","entity":"light.a","tap_action":{"action":"more-info"},
            "hold_action":{"action":"toggle"},"double_tap_action":{"action":"toggle"}}""")
        configured.tap()
        assertEquals(listOf("more-info light.a"), events)
        configured.hold()
        assertEquals(listOf("light.turn_off light.a"), events)
        // `{...defaults, ...config}`: a key left empty in YAML replaces the default with null. handleAction opens More Info
        // for a null tap. Mushroom's hasAction throws on a null hold, so there is nothing to copy: a hold opens More Info.
        val blank = build("""{"type":"custom:mushroom-light-card","entity":"light.a","tap_action":null,"hold_action":null}""")
        blank.tap()
        assertEquals(listOf("more-info light.a"), events)
        blank.hold()
        assertEquals(listOf("more-info light.a"), events)
        val none = build("""{"type":"custom:mushroom-light-card","entity":"light.a","tap_action":{"action":"none"},"hold_action":{"action":"toggle"}}""")
        none.tap()
        assertEquals(emptyList<String>(), events)
        assertTrue(none.isLongClickable)
        none.hold()
        assertEquals("the first hold turned it off", listOf("light.turn_on light.a"), events)
    }
}
