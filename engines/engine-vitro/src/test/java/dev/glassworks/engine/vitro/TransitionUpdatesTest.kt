/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.MushroomHumidifierCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A card Vitro built once follows its entity as HA's card renders again (#1072–#1076): HA's `render()` checks
 * `!stateObj` and the entity's availability every time, so a card built while its entity was there shows HA's
 * "Entity not found" warning when HA removes it and itself again when it's back, and a control HA disables while the
 * entity is unavailable takes no tap. The parity harness's `t-*` cases check the drawing; these check the update path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TransitionUpdatesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, _, _ -> calls += "$d.$s" }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("id", "u-admin").put("is_admin", true) },
        )
    }

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun View.shownIn(root: View): Boolean {
        var v: View? = this
        while (v != null) {
            if (v.visibility != View.VISIBLE) return false
            if (v === root) return true
            v = v.parent as? View
        }
        return true
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.shownIn(v) && it.text.isNotEmpty() }.map { it.text.toString() }

    /** HA's subscription has answered for [ids]: from now on one without a state doesn't exist. */
    private fun answered(vararg ids: String) {
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(ids.toSet(), owner)
    }

    /** HA removes [id], as its subscription reports a deleted entity (`r`). */
    private fun remove(id: String) {
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf(id))))
        idle()
    }

    private fun light(state: String = "on") =
        EntityState("light.kitchen", state, mapOf("friendly_name" to "Kitchen", "brightness" to 166))

    @Test fun aChipWhoseEntityGoesRendersNothingButKeepsItsGapInTheRow() {
        store.putLocal(light())
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio")))
        answered("light.kitchen", "switch.patio")
        val chips = dev.glassworks.engine.vitro.cards.MushroomChipsCardView(ctx, card(
            """{"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": "light.kitchen"}, {"type": "entity", "entity": "switch.patio"}]}""",
        ))
        fun lay() {
            chips.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            chips.layout(0, 0, chips.measuredWidth, chips.measuredHeight)
        }
        lay()
        val (first, second) = (0 until chips.childCount).map { chips.getChildAt(it) }
        assertEquals(0, first.left)
        remove("light.kitchen")
        lay()
        // Mushroom's chip renders `nothing`, its element stays a flex item: 0 x 0, the row's 8 px gap after it.
        assertEquals(View.INVISIBLE, first.visibility)
        assertEquals(0, first.width)
        assertEquals(Math.round(8 * activity.resources.displayMetrics.density), second.left)
        // Back: the chip draws again where it was.
        store.putLocal(light())
        idle()
        lay()
        assertEquals(View.VISIBLE, first.visibility)
        assertEquals(0, first.left)
    }

    @Test fun aButtonBuiltWithItsEntityWarnsOnceHaRemovesItAndComesBackWithIt() {
        answered("light.kitchen")
        store.putLocal(light())
        val button = ButtonCardView(ctx, card("""{"type": "button", "entity": "light.kitchen"}"""))
        idle()
        assertNull(button.entityNotFoundView)
        assertEquals(listOf("Kitchen"), texts(button))

        remove("light.kitchen")
        assertNotNull("hui-button-card renders hui-warning once its entity is gone", button.entityNotFoundView)
        assertEquals(listOf("Entity not found"), texts(button))
        // hui-warning has no action: the button's toggle doesn't run.
        button.performClick()
        assertTrue("no call while the warning shows: $calls", calls.isEmpty())

        store.putLocal(light())
        idle()
        assertNull("the button again once its entity is back", button.entityNotFoundView)
        assertEquals(listOf("Kitchen"), texts(button))
    }

    @Test fun aTileWithFeaturesShowsOnlyTheWarningWhileItsEntityIsGone() {
        answered("light.kitchen")
        store.putLocal(light())
        val tile = TileCardView(ctx, card("""{"type": "tile", "entity": "light.kitchen", "features": [{"type": "light-brightness"}]}"""))
        idle()
        remove("light.kitchen")
        val warning = tile.missingWarning
        assertNotNull(warning)
        // Nothing of the tile's own shows beside it: no name, no feature.
        assertEquals(listOf("Entity not found"), texts(tile))
        store.putLocal(light())
        idle()
        assertNull(tile.missingWarning)
        assertTrue(texts(tile).contains("Kitchen"))
    }

    @Test fun anEntitiesRowWarnsInItsPlaceWhileItsEntityIsGone() {
        answered("light.kitchen", "switch.heater")
        store.putLocal(light())
        store.putLocal(EntityState("switch.heater", "on", mapOf("friendly_name" to "Heater")))
        val entities = EntitiesCardView(ctx, card("""{"type": "entities", "entities": ["light.kitchen", "switch.heater"]}"""))
        idle()
        fun rows() = all(entities).filterIsInstance<EntityRowView>().filter { it.shownIn(entities) }.map { it.nameText.toString() }
        assertEquals(listOf("Kitchen", "Heater"), rows())
        assertTrue(texts(entities).isEmpty())

        remove("light.kitchen")
        // hui-generic-entity-row renders hui-warning in the row's place.
        assertEquals(listOf("Heater"), rows())
        assertEquals(listOf("Entity not found"), texts(entities))

        store.putLocal(light())
        idle()
        assertEquals(listOf("Kitchen", "Heater"), rows())
        assertTrue(texts(entities).isEmpty())
    }

    @Test fun theToggleFeatureTakesNoTapWhileItsSwitchIsUnavailable() {
        answered("switch.heater")
        store.putLocal(EntityState("switch.heater", "on", mapOf("friendly_name" to "Heater")))
        val tile = TileCardView(ctx, card("""{"type": "tile", "entity": "switch.heater", "features": [{"type": "toggle"}]}"""))
        idle()
        val halves = all(tile).filter { it.contentDescription == "On" || it.contentDescription == "Off" }
        assertEquals(2, halves.size)
        halves.first { it.contentDescription == "Off" }.performClick()
        assertEquals(listOf("switch.turn_off"), calls)

        calls.clear()
        store.putLocal(EntityState("switch.heater", "unavailable", mapOf("friendly_name" to "Heater")))
        idle()
        // ha-control-switch `disabled`: at half opacity, and a tap (even one already on its way) sends nothing.
        assertEquals(0.5f, (halves.first().parent.parent as View).alpha)
        halves.forEach { assertTrue("${it.contentDescription} is disabled", !it.isEnabled) }
        halves.forEach { it.performClick() }
        assertTrue("no call while unavailable: $calls", calls.isEmpty())

        store.putLocal(EntityState("switch.heater", "off", mapOf("friendly_name" to "Heater")))
        idle()
        halves.first { it.contentDescription == "On" }.performClick()
        assertEquals(listOf("switch.turn_on"), calls)
    }

    @Test fun aMushroomCardGetsItsOwnTapActionBackWithItsEntity() {
        answered("humidifier.nursery")
        fun humidifier() = EntityState("humidifier.nursery", "on", mapOf("friendly_name" to "Nursery", "humidity" to 45))
        store.putLocal(humidifier())
        val card = MushroomHumidifierCardView(ctx, card("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.nursery"}"""))
        idle()
        // The humidifier card's own default tap (humidifier-card.ts setConfig): a toggle, with no tap_action configured.
        card.performClick()
        assertEquals(listOf("humidifier.turn_off"), calls)

        calls.clear()
        remove("humidifier.nursery")
        // renderNotFound's `mushroom-state-item disabled`: no tap, hold or icon action.
        assertTrue(!card.iconView.isClickable && !card.isClickable && !card.isLongClickable)
        card.performClick()
        card.performLongClick()
        assertTrue("no call while the entity is missing: $calls", calls.isEmpty())

        store.putLocal(humidifier())
        idle()
        assertTrue("the card's own toggle is back", card.isClickable)
        card.performClick()
        assertEquals(listOf("humidifier.turn_off"), calls)
    }

    @Test fun aButtonRowKeepsWhatItDrewWhenItsEntityGoes() {
        answered("light.kitchen")
        store.putLocal(light())
        val entities = EntitiesCardView(ctx, card("""{"type": "entities", "entities": [{"type": "button", "entity": "light.kitchen"}]}"""))
        idle()
        fun icon() = all(entities).filterIsInstance<MdiIconView>().single { it.shownIn(entities) }
        val before = icon().icon
        assertEquals(listOf("Kitchen", "Run"), texts(entities))

        remove("light.kitchen")
        // hui-button-row's `hass` isn't reactive: HA never renders the row again, so the icon (the bulb) and the name
        // stay (t-row-button-added-to-removed). Its button still shows.
        assertEquals(before, icon().icon)
        assertEquals(listOf("Kitchen", "Run"), texts(entities))

        store.putLocal(light())
        idle()
        assertEquals(before, icon().icon)
        assertEquals(listOf("Kitchen", "Run"), texts(entities))
    }

    @Test fun aPictureGlanceIconWarnsInsteadOfDrawingTheDefaultIconWhileItsEntityIsGone() {
        answered("light.kitchen", "switch.patio")
        store.putLocal(light())
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio")))
        val glance = PictureCardView(ctx, card("""{"type": "picture-glance", "image": "/local/floor.png", "entities": ["light.kitchen", "switch.patio"]}"""))
        idle()
        val icons = all(glance).filterIsInstance<MdiIconView>().filter { it.shownIn(glance) }
        assertEquals(2, icons.size)
        val bulb = icons[0].icon
        assertTrue(bulb != "mdi:alert-outline")
        // The icon is tappable: the light toggles.
        (icons[0].parent as View).performClick()
        assertEquals(listOf("light.turn_off"), calls)

        calls.clear()
        remove("light.kitchen")
        // `_renderEntity`: hui-warning-element (mdi:alert-outline, no action) for an entity HA doesn't have, not the
        // default icon HA's state icon would pick for no state (t-picture-glance-added-to-removed).
        assertEquals("mdi:alert-outline", icons[0].icon)
        (icons[0].parent as View).performClick()
        assertTrue("no call while the warning shows: $calls", calls.isEmpty())
        // At the row's top, not centered in the 40 px button (the neighbour's icon stays centered).
        assertEquals(android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL, (icons[0].layoutParams as android.widget.FrameLayout.LayoutParams).gravity)
        assertEquals(android.view.Gravity.CENTER, (icons[1].layoutParams as android.widget.FrameLayout.LayoutParams).gravity)

        store.putLocal(light())
        idle()
        assertEquals(bulb, icons[0].icon)
        assertEquals(android.view.Gravity.CENTER, (icons[0].layoutParams as android.widget.FrameLayout.LayoutParams).gravity)
        (icons[0].parent as View).performClick()
        assertEquals(listOf("light.turn_off"), calls)
    }

    @Test fun aPictureElementTakesNoTapOrHoldWhileItsEntityIsMissing() {
        answered("light.kitchen")
        store.putLocal(light())
        val card = PictureElementsCardView(ctx, card("""{"type": "picture-elements", "image": "/local/floor.png", "elements": [
            {"type": "state-icon", "entity": "light.kitchen", "style": {"left": "50%", "top": "50%"},
             "tap_action": {"action": "perform-action", "perform_action": "light.turn_off"},
             "hold_action": {"action": "perform-action", "perform_action": "light.turn_on"}}]}"""))
        idle()
        val element = all(card).single { it.isLongClickable }
        element.performClick()
        element.performLongClick()
        assertEquals(listOf("light.turn_off", "light.turn_on"), calls)

        calls.clear()
        remove("light.kitchen")
        // hui-warning-element has no action handler: neither the tap nor the hold acts.
        element.performClick()
        element.performLongClick()
        assertTrue("no call while the entity is missing: $calls", calls.isEmpty())

        store.putLocal(light())
        idle()
        element.performClick()
        element.performLongClick()
        assertEquals(listOf("light.turn_off", "light.turn_on"), calls)
    }
}
