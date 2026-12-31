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
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.After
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
        fun trackTemplate(): () -> Unit {
            val token = Any()
            liveTemplates += token
            return { liveTemplates -= token }
        }
        vv.useTestSession(testSession(
            store = store,
            accessToken = { FakeHaServer.TOKEN },
            subscribeTemplate = { _, _ -> trackTemplate() },
            subscribeWs = { msg, _, _ -> if (msg.optString("type") == "render_template") trackTemplate() else ({}) },
        ))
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

    private val islandServers = ArrayList<VitroIslandServer>()

    @After fun stopIslandServers() {
        islandServers.forEach { runCatching { it.stop() } }
    }

    /** A card context whose custom cards open island pages ([RecordingPage]) on [server]. */
    private fun islandCtx(store: EntityStore, server: VitroIslandServer, pages: MutableList<RecordingPage>) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = server, openIslandPage = { RecordingPage(activity).also { pages += it } },
    )

    @Suppress("UNCHECKED_CAST")
    private fun slots(s: VitroIslandServer): Map<String, VitroIslandServer.SlotHandler> =
        s.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(s) as Map<String, VitroIslandServer.SlotHandler>

    /** Takes [v] out of its parent and puts it back where it was (a layout move): a detach, then an attach. */
    private fun move(v: View) {
        val parent = v.parent as ViewGroup
        val at = parent.indexOfChild(v)
        val lp = v.layoutParams
        parent.removeView(v)
        parent.addView(v, at, lp)
        idle()
    }

    private fun words(v: View) = all(v).flatMap(::drawnWords).joinToString(" ")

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
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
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
        assertEquals("only the Mushroom chip and title subscribe to templates", 2, liveTemplates.size)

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
    }

    /**
     * A plant-status card that failed while off the window (its error card already in) doesn't follow its sensors
     * again when it's attached: its attach checks the failure, as the card's other own work does.
     */
    @Test
    fun aFailedPlantStatusDoesNotFollowItsSensorsAgainOnAttach() {
        val store = EntityStore()
        put(store, "sensor.fern_moisture", "40")
        put(store, "plant.fern", "ok", "sensors" to mapOf("moisture" to "sensor.fern_moisture"), "moisture" to 40)
        val vv = vitroView(store, dashboard("""{"type": "plant-status", "entity": "plant.fern"}"""))
        activity.setContentView(FrameLayout(activity).apply { addView(vv) })
        idle()
        val plant = all(vv).filterIsInstance<PlantStatusCardView>().single()
        val parent = plant.parent as ViewGroup
        val at = parent.indexOfChild(plant)
        val lp = plant.layoutParams
        parent.removeView(plant)
        assertEquals("detached, it follows nothing", 0, store.listenerCount("sensor.fern_moisture"))
        plant.fail("update", IllegalStateException("test"))
        idle()

        parent.addView(plant, at, lp)
        idle()
        assertTrue(plant.isAttachedToWindow)
        assertEquals("back on screen, the failed card follows nothing", 0, store.listenerCount("sensor.fern_moisture"))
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
    // ---- Islands in what a release path drops close with it

    /**
     * auto-entities whose `card:` is a custom card drawn as an island, in a view built out of the window: each inner
     * card it replaces closes its page and slot, rather than keeping a page open for good.
     */
    @Test
    fun autoEntitiesClosesTheIslandOfTheInnerCardItReplaces() {
        val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val ctx = islandCtx(store, server, pages)
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:auto-entities", "card": {"type": "custom:acme-list"},
            "filter": {"include": [{"domain": "light"}]}}"""))
        val auto = AutoEntitiesCardView(ctx, config) { inner -> WebIslandCardView(ctx, inner) }
        assertFalse(auto.isAttachedToWindow)
        assertEquals("the empty list's island", 1, pages.size)

        put(store, "light.desk", "on")
        idle()
        put(store, "light.porch", "on")
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf("light.desk", "light.porch"), auto.matchedEntities)
        assertEquals("one island per inner card built", 3, pages.size)
        assertEquals("only the inner card shown keeps its page", listOf(true, true, false), pages.map { it.closed })
        assertEquals("and its slot", 1, slots(server).size)
    }

    @Test fun aWrapperThatThrowsWhileBuildingClosesItsChildIsland() {
        val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val owner = VitroView(activity, store, 0)
        val wrapper = LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack","cards":[{"type":"custom:acme-card"}]}"""))
        owner.testCards = { card, ctx ->
            if (card !== wrapper) null else {
                owner.buildCard(card.childCards.single(), ctx, false)
                error("wrapper failed after building its child")
            }
        }
        owner.buildCard(wrapper, islandCtx(store, server, pages), false)
        assertTrue(pages.single().closed)
        assertTrue(slots(server).isEmpty())
    }

    /** A card with island cards inside that fails before its first attach closes their pages and slots. */
    @Test
    fun aCardSurfaceThatFailsBeforeItsFirstAttachClosesTheIslandsItHeld() {
        val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val ctx = islandCtx(EntityStore(), server, pages)
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [
            {"type": "custom:acme-card"}, {"type": "custom:acme-card"}]}"""))
        val stack = StackInCardView(ctx, config, { child -> WebIslandCardView(ctx, child) })
        assertEquals(2, pages.size)
        assertEquals(2, slots(server).size)

        stack.showErrorTile()
        idle()
        assertTrue("both pages close", pages.all { it.closed })
        assertTrue("and their slots go", slots(server).isEmpty())
    }

    // ---- What stays live: a card on screen that's moved still follows its state

    /**
     * A heading and a Mushroom chips row on screen that a layout moves (a detach, then an attach) still follow their
     * entities, once each: the drop's release never touches a card that's only moved.
     */
    @Test
    fun aHeadingAndAChipsRowMovedOnScreenStillFollowTheirEntities() {
        val store = EntityStore()
        put(store, "sensor.mode", "eco")
        put(store, "sensor.fan", "low")
        val vv = vitroView(store, dashboard("""
            {"type": "heading", "heading": "Hall", "badges": [{"type": "entity", "entity": "sensor.mode"}]},
            {"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": "sensor.fan"}]}"""))
        activity.setContentView(FrameLayout(activity).apply { addView(vv) })
        idle()
        val heading = all(vv).filterIsInstance<HeadingCardView>().single()
        val chips = all(vv).filterIsInstance<MushroomChipsCardView>().single()
        assertTrue(words(heading), "eco" in words(heading).lowercase())
        assertTrue(words(chips), "low" in words(chips).lowercase())

        move(heading)
        move(chips)
        assertEquals("the heading follows its badge's entity once", 1, store.listenerCount("sensor.mode"))
        assertEquals("the chip follows its entity once", 1, store.listenerCount("sensor.fan"))
        put(store, "sensor.mode", "comfort")
        put(store, "sensor.fan", "high")
        idle()
        assertTrue(words(heading), "comfort" in words(heading).lowercase())
        assertTrue(words(chips), "high" in words(chips).lowercase())
    }

    /** auto-entities on screen that a layout moves still follows the store: a new match shows. */
    @Test
    fun autoEntitiesMovedOnScreenStillFollowsTheStore() {
        val store = EntityStore()
        put(store, "light.desk", "on")
        val vv = vitroView(store, dashboard("""{"type": "custom:auto-entities", "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light"}]}}"""))
        activity.setContentView(FrameLayout(activity).apply { addView(vv) })
        idle()
        val auto = all(vv).filterIsInstance<AutoEntitiesCardView>().single()
        assertEquals(listOf("light.desk"), auto.matchedEntities)

        move(auto)
        put(store, "light.porch", "on")
        idle()
        assertEquals(listOf("light.desk", "light.porch"), auto.matchedEntities)
        assertEquals("the new inner card follows light.desk, once", 1, store.listenerCount("light.desk"))
        assertTrue("and the new match", store.listenerCount("light.porch") > 0)
    }
}
