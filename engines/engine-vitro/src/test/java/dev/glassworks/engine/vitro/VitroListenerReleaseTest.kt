/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AutoEntitiesCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The paths #1491's review left open, each counted on the store: a card that swaps out cards or listens from its
 * build releases what it held when the view that owns it is dropped or the card fails, through #1491's one mechanism
 * ([dev.glassworks.engine.vitro.ui.releaseBuildListeners], `endOnDrop`, [dev.glassworks.engine.vitro.ui.CardSurface.endSubscriptions]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroListenerReleaseTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** The template subscriptions live now: one token per subscription, gone once its handle ends it. */
    private val liveTemplates = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())

    private fun vitroView(store: EntityStore, dashboard: String): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                subscribeTemplate = { _, _ ->
                    val token = Any()
                    liveTemplates += token
                    ({ liveTemplates -= token; Unit })
                },
            )
        }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
        return vv
    }

    /** One view holding [cards] (a JSON array's items). */
    private fun dashboard(cards: String) = """{"views": [{"title": "Home", "cards": [$cards]}]}"""

    /** Another dashboard: the view built before goes without a detach. */
    private fun dropView(vv: VitroView) {
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Other", "cards": []}]}""")), null)
        idle()
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun put(store: EntityStore, id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Kitchen", *attrs)))

    // ---- A card that fails swaps its cards out: they go as a drop would end them

    /**
     * A card with cards inside (stack-in-card) that fails before its first attach (a view built out of the window)
     * puts HA's error card in their place: the cards it held were never attached, so never detached, and their
     * listeners end with the swap instead of staying for good (the view's drop walks the error card, not them).
     */
    @Test
    fun aCardSurfaceThatFailsBeforeItsFirstAttachReleasesTheCardsItHeld() {
        val store = EntityStore()
        put(store, "light.desk", "on")
        put(store, "light.lamp", "on")
        put(store, "input_boolean.guest", "on")
        val vv = vitroView(store, dashboard("""{"type": "custom:stack-in-card", "cards": [
            {"type": "tile", "entity": "light.desk"},
            {"type": "tile", "entity": "light.lamp", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}]}]}"""))
        idle()
        assertFalse("built out of the window", vv.isAttachedToWindow)
        val stack = all(vv).filterIsInstance<StackInCardView>().single()
        assertTrue("the tile follows its entity", store.listenerCount("light.desk") > 0)
        assertTrue("the conditional follows its condition", store.listenerCount("input_boolean.guest") > 0)

        stack.showErrorTile()
        idle()
        assertTrue("the error card is in", all(stack).none { it is TileCardView })
        assertEquals("nothing follows the tile's entity", 0, store.listenerCount("light.desk"))
        assertEquals("nor the other tile's", 0, store.listenerCount("light.lamp"))
        assertEquals("nor its condition", 0, store.listenerCount("input_boolean.guest"))
        dropView(vv)
        assertEquals(0, store.listenerCount("light.desk"))
    }

    /**
     * The guard round a card that isn't a [dev.glassworks.engine.vitro.ui.CardSurface] (a vertical stack) swaps in
     * HA's error card before the card's first attach: the cards inside the stack let go of their entities with it.
     */
    @Test
    fun aGuardThatSwapsInTheErrorCardBeforeTheFirstAttachReleasesTheCard() {
        val store = EntityStore()
        put(store, "light.desk", "on")
        val vv = vitroView(store, dashboard("""{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.desk"}]}"""))
        idle()
        assertFalse(vv.isAttachedToWindow)
        val guard = all(vv).filterIsInstance<ContainedCard>().first { g -> all(g).any { it is TileCardView } }
        assertTrue("the tile follows its entity", store.listenerCount("light.desk") > 0)

        guard.showErrorCard()
        idle()
        assertTrue("the error card is in", all(guard).none { it is TileCardView })
        assertEquals("nothing follows the tile's entity", 0, store.listenerCount("light.desk"))
        dropView(vv)
        assertEquals(0, store.listenerCount("light.desk"))
    }

    // ---- auto-entities rebuilds its inner card

    /**
     * auto-entities follows the store from its build, so a view out of the window rebuilds its inner card as the
     * matches change: the inner card it replaces (never attached) lets go of its entities, and the card's own store
     * listener ends when the view is dropped.
     */
    @Test
    fun autoEntitiesReleasesTheInnerCardItReplacesAndItsOwnListenerOnDrop() {
        val store = EntityStore()
        val vv = vitroView(store, dashboard("""{"type": "custom:auto-entities", "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light"}]}}"""))
        idle()
        val anyBefore = store.anyListenerCount()
        put(store, "light.desk", "on")
        idle()
        put(store, "light.porch", "on")
        idle()
        assertFalse(vv.isAttachedToWindow)
        val auto = all(vv).filterIsInstance<AutoEntitiesCardView>().single()
        assertEquals(listOf("light.desk", "light.porch"), auto.matchedEntities)
        assertEquals("one row follows light.desk: the inner card it replaced follows nothing", 1, store.listenerCount("light.desk"))

        dropView(vv)
        assertEquals(0, store.listenerCount("light.desk"))
        assertEquals(0, store.listenerCount("light.porch"))
        assertEquals("the card follows the store no more", anyBefore - 1, store.anyListenerCount())
    }

    // ---- Cards that listen from their build on their own

    /**
     * Heading, Mushroom chips and Mushroom title subscribe from their build (entities and templates), and a view
     * dropped without ever being attached ends those too.
     */
    @Test
    fun headingAndMushroomRowsDroppedWithoutAnAttachKeepNoListener() {
        val store = EntityStore()
        put(store, "sensor.hall", "15.0")
        put(store, "light.porch", "on")
        put(store, "input_boolean.guest", "on")
        val vv = vitroView(store, dashboard("""
            {"type": "heading", "heading": "{{ 'Hall' }}", "badges": [{"type": "entity", "entity": "sensor.hall"}]},
            {"type": "custom:mushroom-chips-card", "chips": [
              {"type": "entity", "entity": "light.porch"},
              {"type": "conditional", "conditions": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}],
               "chip": {"type": "template", "content": "{{ 'x' }}"}}]},
            {"type": "custom:mushroom-title-card", "title": "{{ 'Title' }}"}"""))
        idle()
        assertFalse(vv.isAttachedToWindow)
        assertTrue("the heading's badge follows its entity", store.listenerCount("sensor.hall") > 0)
        assertTrue("the chip follows its entity", store.listenerCount("light.porch") > 0)
        assertTrue("the conditional chip follows its condition", store.listenerCount("input_boolean.guest") > 0)
        assertEquals("the heading's, the chip's and the title's templates", 3, liveTemplates.size)

        dropView(vv)
        assertEquals(0, store.listenerCount("sensor.hall"))
        assertEquals(0, store.listenerCount("light.porch"))
        assertEquals(0, store.listenerCount("input_boolean.guest"))
        assertEquals("no template stays subscribed", 0, liveTemplates.size)
    }

    /** plant-status follows the plant's sensors from its build: a drop without an attach ends them. */
    @Test
    fun plantStatusDroppedWithoutAnAttachLetsGoOfItsSensors() {
        val store = EntityStore()
        put(store, "sensor.fern_moisture", "40")
        put(store, "plant.fern", "ok", "sensors" to mapOf("moisture" to "sensor.fern_moisture"), "moisture" to 40)
        val vv = vitroView(store, dashboard("""{"type": "plant-status", "entity": "plant.fern"}"""))
        idle()
        assertFalse(vv.isAttachedToWindow)
        assertTrue("the card follows its sensor", store.listenerCount("sensor.fern_moisture") > 0)

        dropView(vv)
        assertEquals(0, store.listenerCount("sensor.fern_moisture"))
        assertEquals(0, store.listenerCount("plant.fern"))
    }

    /** A plant-status card that fails lets go of its sensors at once, and doesn't follow them again on its next attach. */
    @Test
    fun plantStatusThatFailsLetsGoOfItsSensors() {
        val store = EntityStore()
        put(store, "sensor.fern_moisture", "40")
        put(store, "plant.fern", "ok", "sensors" to mapOf("moisture" to "sensor.fern_moisture"), "moisture" to 40)
        val vv = vitroView(store, dashboard("""{"type": "plant-status", "entity": "plant.fern"}"""))
        val host = FrameLayout(activity).apply { addView(vv) }
        activity.setContentView(host)
        idle()
        val plant = all(vv).filterIsInstance<PlantStatusCardView>().single()
        assertTrue(store.listenerCount("sensor.fern_moisture") > 0)

        // As a throw in its own code fails it: the error card comes in on the next main-thread message.
        plant.fail("update", IllegalStateException("test"))
        idle()
        assertTrue("it failed", plant.failure != null)
        assertEquals("the failed card follows its sensor no more", 0, store.listenerCount("sensor.fern_moisture"))
        // A layout move: the failed card leaves the window and comes back.
        val parent = plant.parent as ViewGroup
        val at = parent.indexOfChild(plant)
        val lp = plant.layoutParams
        parent.removeView(plant)
        parent.addView(plant, at, lp)
        idle()
        assertTrue(plant.isAttachedToWindow)
        assertEquals("nor again once it's back on screen", 0, store.listenerCount("sensor.fern_moisture"))
    }

    /** shopping-list watches the store until its pick is settled, from its build: a drop without an attach ends it. */
    @Test
    fun shoppingListDroppedWithoutAnAttachStopsWatching() {
        val store = EntityStore()
        val vv = vitroView(store, dashboard("""{"type": "shopping-list"}"""))
        idle()
        assertFalse(vv.isAttachedToWindow)
        assertTrue("it waits for HA's registry", store.listenerCount(EntityStore.DISPLAY_KEY) > 0)

        dropView(vv)
        assertEquals(0, store.listenerCount(EntityStore.DISPLAY_KEY))
    }
}
