/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ShoppingListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.PageStates
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.pageStates
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What depends on a state from outside its card, on a page that waits: nothing runs, and the first frame is right. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingPageConditionsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    /** Templates that are asked for now. */
    private val templates = ArrayList<String>()

    @After fun done() {
        VitroClock.reset()
        HaDisplay.reset()
    }

    private val above = """"visibility":[{"condition":"numeric_state","entity":"sensor.power","above":100}]"""
    private val below = """"visibility":[{"condition":"numeric_state","entity":"sensor.power","below":100}]"""
    private val home = """{"path":"home","cards":[{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/room"}}]}"""

    /** Cards, a card in a stack, a section, a badge and a Mushroom card's rows go by the power or the light. */
    private val sections = """{"path":"room","subview":true,"type":"sections","max_columns":2,
        "badges":[{"type":"entity","entity":"light.hall",$above}],
        "sections":[
            {"type":"grid","cards":[
                {"type":"markdown","content":"{{ 'high' }}",$above},
                {"type":"markdown","content":"{{ 'low' }}",$below},
                {"type":"vertical-stack","cards":[{"type":"markdown","content":"In a stack",$above},{"type":"markdown","content":"Always"}]},
                {"type":"custom:mushroom-light-card","entity":"light.hall","show_brightness_control":true,"collapsible_controls":true},
                {"type":"markdown","content":"Under the light"}]},
            {"type":"grid",$above,"cards":[{"type":"markdown","content":"A section"}]},
            {"type":"grid","cards":[{"type":"markdown","content":"The last section"}]}]}"""

    private val masonry = """{"path":"room","subview":true,"cards":[
        {"type":"shopping-list"},
        {"type":"conditional","conditions":[{"condition":"numeric_state","entity":"sensor.power","above":100}],"card":{"type":"markdown","content":"{{ 'high' }}"}},
        {"type":"markdown","content":"{{ 'low' }}",$below},
        {"type":"markdown","content":"Always"}]}"""

    private fun put(store: EntityStore, power: Int, light: Boolean) {
        store.putLocal(EntityState("sensor.power", "$power", mapOf("unit_of_measurement" to "W")))
        store.putLocal(EntityState("light.hall", if (light) "on" else "off", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to if (light) 128 else null)))
        store.putLocal(EntityState("todo.groceries", "4", mapOf("supported_features" to 15)))
    }

    private fun page(store: EntityStore, room: String, cards: ((CardConfig, VitroCardContext) -> View?)? = null): VitroView {
        val owner = VitroView(activity, store, Color.BLACK).apply {
            testCards = cards
            resourcesList = emptyList()
            idlePreparer.runWarmup = { it() }
            idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false) }
            useTestSession(VitroSession(
                haBase = "http://127.0.0.1:9", store = store, accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                // HA's error card shows its title to an administrator.
                haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
                subscribeTemplate = { body, _ ->
                    val text = body.toString()
                    templates += text
                    { templates -= text }
                },
            ))
        }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        layout(owner)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$home,$room]}""")), "home")
        return owner
    }

    private fun layout(owner: VitroView) {
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun frame(owner: VitroView): Bitmap {
        layout(owner)
        owner.viewTreeObserver.dispatchOnPreDraw()
        return Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
    }

    private fun look(owner: VitroView): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View, x: Int, y: Int) {
            if (v.visibility != View.VISIBLE) return
            val at = Rect(x + v.left, y + v.top, x + v.right, y + v.bottom).toShortString()
            if (v is CardSurface) out += "card $at ${v.alpha}"
            if (v is TextView && !v.text.isNullOrEmpty()) out += "$at ${v.text}"
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), x + v.left - v.scrollX, y + v.top - v.scrollY)
        }
        walk(owner.viewCache.getValue(1), 0, 0)
        return out
    }

    /** The seconds with a message for the main thread in a minute of changes: the power and the light each second, over the limit and back. */
    private fun messages(store: EntityStore): List<String> {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val messages = ArrayList<String>()
        repeat(60) { second ->
            put(store, power = if (second % 2 == 0) 200 + second else second, light = second % 2 == 0)
            if (!main.isIdle) messages += "$second"
            val next = main.nextScheduledTaskTime
            if (!next.isZero && next.toMillis() <= SystemClock.uptimeMillis() + 1_000L) messages += "$second: in ${next.toMillis() - SystemClock.uptimeMillis()} ms, ${queue()}"
            idle(1_000)
        }
        return messages
    }

    /** The page is prepared, and the window has stopped looking after its surface (SurfaceRecovery, some 9 s from the start). */
    private fun settle() = idle(12_000)

    /** What the main thread has in its queue, by name. */
    private fun queue(): String {
        val out = StringBuilder()
        Looper.getMainLooper().dump({ line -> if ("callback=" in line || "what=" in line) out.append(line.trim()).append("; ") }, "")
        return out.toString()
    }

    private fun waits(room: String, visited: Boolean, high: Boolean) {
        VitroClock.freeze(1_800_000_600_000L)
        val store = EntityStore()
        put(store, power = if (high) 50 else 150, light = !high)
        val owner = page(store, room)
        settle()
        assertTrue(1 in owner.viewCache.preparedViews)
        if (visited) {
            owner.navigateToView("room")
            idle(3_000)
            owner.navigateToView("home")
            idle(3_000)
        } else {
            assertEquals("nothing is asked for a page that was never open", emptyList<String>(), templates)
        }
        val tree = owner.viewCache.getValue(1)
        assertEquals("messages in a minute", emptyList<String>(), messages(store))
        put(store, power = if (high) 150 else 50, light = high)
        assertTrue(Shadows.shadowOf(Looper.getMainLooper()).isIdle)

        owner.navigateToView("room")
        // At once, before any message runs: the gates went by what the conditions say now.
        val asked = templates.toList()
        if (!visited) {
            assertEquals("$asked", 1, asked.size)
            assertTrue("$asked", (if (high) "high" else "low") in asked.single())
        } else {
            assertTrue("$asked", asked.any { (if (high) "high" else "low") in it })
        }
        val first = frame(owner)
        val firstLook = look(owner)
        assertSame(tree, owner.viewCache[1])
        assertEquals(high, firstLook.any { "A section" in it })
        assertEquals(high, firstLook.any { "In a stack" in it })

        val fresh = page(store, room).also { it.idlePreparer.stop() }
        fresh.navigateToView("room")
        val expected = frame(fresh)
        assertEquals(look(fresh), firstLook)
        assertTrue("the first frame differs from a page built now", expected.sameAs(first))
    }

    @Test fun conditionsOfAPreparedPageRestAndTurnTrueBeforeItsFirstFrame() = waits(sections, visited = false, high = true)
    @Test fun conditionsOfAPreparedPageRestAndTurnFalseBeforeItsFirstFrame() = waits(sections, visited = false, high = false)
    @Test fun conditionsOfAVisitedPageRestAndTurnTrueBeforeItsFirstFrame() = waits(sections, visited = true, high = true)
    @Test fun conditionsOfAVisitedPageRestAndTurnFalseBeforeItsFirstFrame() = waits(sections, visited = true, high = false)

    /** Which list is the shopping list isn't known until the entity registry is in. Until then every change of any state is looked at. */
    @Test fun aShoppingListWithoutItsPickRestsAndIsThereAsThePageOpens() {
        HaDisplay.reset()
        val store = EntityStore()
        put(store, 50, false)
        val owner = page(store, masonry)
        settle()
        assertTrue(1 in owner.viewCache.preparedViews)
        assertEquals("messages in a minute", emptyList<String>(), messages(store))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"todo.groceries","pl":"shopping_list"}]}"""))
        put(store, 150, true)
        assertTrue(Shadows.shadowOf(Looper.getMainLooper()).isIdle)
        owner.navigateToView("room")
        layout(owner)
        val list = views(owner.viewCache.getValue(1)).filterIsInstance<ShoppingListCardView>().single()
        assertEquals("todo.groceries", list.shown)
        assertEquals(1, list.childCount)
        assertEquals("the pick stands: it looks no more", 0, afterwards(store))
    }

    /** Cards that follow more than their own entity: a plant's sensors, the groups in a group's row, a filter's entities. */
    @Test fun cardsWithEntitiesOfTheirEntitiesRestOnAVisitedPage() {
        val store = EntityStore()
        fun change(on: Boolean) {
            put(store, if (on) 200 else 20, on)
            store.putLocal(EntityState("group.inner", if (on) "on" else "off", mapOf("entity_id" to listOf("light.hall"))))
        }
        change(false)
        store.putLocal(EntityState("plant.fern", "ok", mapOf("sensors" to mapOf("moisture" to "sensor.power"), "moisture" to 20, "unit_of_measurement_dict" to mapOf("moisture" to "%"))))
        store.putLocal(EntityState("group.outer", "off", mapOf("entity_id" to listOf("group.inner"))))
        val more = """{"path":"room","subview":true,"cards":[
            {"type":"plant-status","entity":"plant.fern"},
            {"type":"entities","entities":["group.outer"]},
            {"type":"entity-filter","entities":["light.hall","sensor.power"],"state_filter":["on"],"card":{"type":"glance"}}]}"""
        val owner = page(store, more)
        settle()
        owner.navigateToView("room")
        settle()
        owner.navigateToView("home")
        idle(3_000)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        for (second in 0..9) {
            change(second % 2 == 0)
            assertTrue("second $second: ${queue()}", main.isIdle)
            idle(1_000)
        }
        change(true)
        owner.navigateToView("room")
        frame(owner)
        val first = look(owner)
        val fresh = page(store, more).also { it.idlePreparer.stop() }
        fresh.navigateToView("room")
        frame(fresh)
        assertEquals(look(fresh), first)
    }

    @Test fun oneThatThrowsKeepsNeitherThePageNorTheOthersBack() {
        val store = EntityStore()
        val states = PageStates(View(activity), testContext(activity, store))
        var ran = 0
        states.follow("light.hall") { error("a broken card") }
        states.follow("light.hall") { ran++ }
        states.hide()
        repeat(5) { put(store, it, it % 2 == 0) }
        idle(1_000)
        assertEquals(0, ran)
        val before = VitroFailures.contained
        states.show()
        assertEquals("once, for all that changed", 1, ran)
        assertEquals(before + 1, VitroFailures.contained)
        assertFalse(states.waits)
    }

    /** Throws at every change of the light. */
    private class BrokenCard(ctx: VitroCardContext) : CardSurface(ctx) {
        init {
            addView(TextView(ctx.context).apply { text = "Not broken yet" })
            pageStates(ctx).follow("light.hall") { throw IllegalStateException("a broken card") }
        }
    }

    /** Shows the power. */
    private class PowerCard(ctx: VitroCardContext) : CardSurface(ctx) {
        val label = TextView(ctx.context)

        init {
            addView(label)
            pageStates(ctx).follow("sensor.power") { label.text = ctx.store["sensor.power"]?.state }
        }
    }

    private inline fun <reified T : View> VitroView.card(): T = views(viewCache.getValue(1)).filterIsInstance<T>().single()
    private fun texts(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }

    /** The room with a broken card ([more]: its config) and the power's after it. It was open once, and home shows. */
    private fun withABrokenCard(store: EntityStore, more: String = ""): VitroView {
        put(store, 150, false)
        val room = """{"path":"room","subview":true,"cards":[{"type":"test-broken"$more},{"type":"test-power"}]}"""
        val owner = page(store, room) { card, ctx ->
            when (card.type) {
                "test-broken" -> BrokenCard(ctx)
                "test-power" -> PowerCard(ctx)
                else -> null
            }
        }
        idle(1_000)
        owner.navigateToView("room")
        idle(1_000)
        owner.navigateToView("home")
        idle(1_000)
        assertNull(owner.card<BrokenCard>().failure)
        return owner
    }

    private fun failsAlone(open: Boolean) {
        val store = EntityStore()
        val owner = withABrokenCard(store)
        if (open) owner.navigateToView("room")
        put(store, 175, true)
        if (open) idle(100) else owner.navigateToView("room")
        assertNotNull(owner.card<BrokenCard>().failure)
        assertEquals("the next card is right", "175", owner.card<PowerCard>().label.text.toString())
        idle(100)
        frame(owner)
        assertEquals("HA's error card, in its own place", listOf(ErrorCardView.TITLE), texts(owner.card<BrokenCard>()))
        assertTrue(owner.card<BrokenCard>().isShown && owner.card<PowerCard>().isShown)
        put(store, 180, false)
        idle(100)
        assertEquals("and goes on", "180", owner.card<PowerCard>().label.text.toString())
    }

    @Test fun aCardThatThrowsAsItsPageShowsIsHasErrorCardAndTheNextIsRight() = failsAlone(open = false)
    @Test fun aCardThatThrowsOnTheOpenPageIsHasErrorCardAndTheNextIsRight() = failsAlone(open = true)

    /** An error card still has its card's conditions, on the open page and after a wait. */
    @Test fun aFailedCardStillGoesByItsConditions() {
        val store = EntityStore()
        val owner = withABrokenCard(store, ",$above")
        put(store, 160, true)
        owner.navigateToView("room")
        idle(1_000)
        val broken = owner.card<BrokenCard>()
        assertNotNull(broken.failure)
        assertEquals(View.VISIBLE, broken.visibility)
        put(store, 50, true)
        idle(1_000)
        assertEquals("on the open page", View.GONE, broken.visibility)
        put(store, 160, true)
        idle(1_000)
        assertEquals(View.VISIBLE, broken.visibility)
        owner.navigateToView("home")
        idle(1_000)
        put(store, 50, true)
        owner.navigateToView("room")
        assertEquals("as the page shows", View.GONE, broken.visibility)
    }

    // ---- A change at the moment the page hides, shows or goes ----

    /** Follows the light, and says what it drew: "draw" for a posted one, "catch up" as the page shows. */
    private inner class Followed(val store: EntityStore = EntityStore()) {
        val states = PageStates(View(activity), testContext(activity, store))
        val drew = ArrayList<String>()
        val end = states.follow(listOf("light.hall"), draw = { drew += "draw" }, catchUp = { drew += "catch up" })
        fun change(on: Boolean) = put(store, 1, on)
    }

    @Test fun aChangeAsThePageHidesIsDrawnAsItShows() {
        val it = Followed()
        it.states.onNoteForTests = { it.states.hide() }
        it.change(true)
        it.states.onNoteForTests = null
        idle(1_000)
        assertEquals(emptyList<String>(), it.drew)
        it.states.show()
        idle(1_000)
        assertEquals("not lost, and drawn once", listOf("catch up"), it.drew)
    }

    @Test fun aDrawThatWasPostedBeforeThePageHidWaitsForIt() {
        val it = Followed()
        it.change(true)
        it.states.hide()
        idle(1_000)
        assertEquals("nothing is drawn for a page nobody sees", emptyList<String>(), it.drew)
        it.states.show()
        idle(1_000)
        assertEquals(listOf("catch up"), it.drew)
        // Hidden and shown again before the posted one runs: it finds nothing left to do.
        it.drew.clear()
        it.change(false)
        it.states.hide()
        it.states.show()
        idle(1_000)
        assertEquals(listOf("catch up"), it.drew)
        it.drew.clear()
        it.change(true)
        idle(1_000)
        assertEquals("and the next one is drawn as ever", listOf("draw"), it.drew)
    }

    @Test fun nothingIsDrawnOnceItsEnded() {
        val it = Followed()
        it.change(true)
        it.end()
        idle(1_000)
        assertEquals(emptyList<String>(), it.drew)
    }

    /** The registry's answer is on its way to the main thread as the page goes: no list card is built that nobody would end. */
    @Test fun aShoppingListThatWasDroppedBuildsNoList() {
        HaDisplay.reset()
        val store = EntityStore()
        put(store, 1, false)
        val card = ShoppingListCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"shopping-list"}""")))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"todo.groceries","pl":"shopping_list"}]}"""))
        put(store, 2, false)
        releaseBuildListeners(card)
        idle(1_000)
        assertEquals(0, card.childCount)
        assertNull(card.shown)
    }

    /** What starts to follow a state while its page waits, for an answer that came late, waits from the start. */
    @Test fun whatIsMadeOnAPageThatWaitsWaitsFromTheStart() {
        val store = EntityStore()
        put(store, 50, false)
        val owner = page(store, masonry)
        idle(1_000)
        owner.navigateToView("room")
        idle(1_000)
        owner.navigateToView("home")
        idle(1_000)
        val ctx = testContext(activity, store)
        var draws = 0
        fun follow(): View = View(activity).also { made ->
            (views(owner.viewCache.getValue(1)).first { it is CardSurface }.parent as ViewGroup).addView(made)
            made.pageStates(ctx).follow("light.hall") { draws++ }
        }
        val hidden = follow()
        settle()
        put(store, 50, true)
        assertTrue(queue(), Shadows.shadowOf(Looper.getMainLooper()).isIdle)
        owner.navigateToView("room")
        assertEquals("caught up as the page shows", 1, draws)
        assertFalse(hidden.pageStates(ctx).waits)
        assertFalse(follow().pageStates(ctx).waits)
        assertNull("in no page", View(activity).takeIf { it.pageStates(ctx).waits })
    }

    private fun afterwards(store: EntityStore): Int {
        idle(3_000)
        store.putLocal(EntityState("sensor.other", "1", emptyMap()))
        return if (Shadows.shadowOf(Looper.getMainLooper()).isIdle) 0 else 1
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    /** Someone looks at the page: a condition is followed at once, as before. */
    @Test fun conditionsOnTheOpenPageAreFollowed() {
        val store = EntityStore()
        put(store, 50, false)
        val owner = page(store, sections)
        idle(5_000)
        owner.navigateToView("room")
        idle(1_000)
        layout(owner)
        assertFalse(look(owner).any { "A section" in it })
        put(store, 150, false)
        idle(1_000)
        layout(owner)
        assertTrue(look(owner).any { "A section" in it })
        put(store, 50, false)
        idle(1_000)
        layout(owner)
        assertFalse(look(owner).any { "A section" in it })
    }
}
