/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TodoFirstRead
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Piece
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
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
import org.robolectric.annotation.GraphicsMode

/** January's to-do card has the room its list will take, so the card under it stays where it is (#5278). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodoFirstReadTest {
    private var open: FirstReadPage? = null
    private fun list(state: String, features: Int = 15) =
        EntityState("todo.home", state, mapOf("friendly_name" to "Home", "supported_features" to features))

    private fun page(
        state: String, version: String? = "2027.1.0", density: Float = 1f, more: String = "", features: Int = 15, sections: Boolean = false,
    ): FirstReadPage {
        open?.close()
        return FirstReadPage(version, """{"type":"todo-list","entity":"todo.home"$more}""", density, states = listOf(list(state, features)), sections = sections)
            .also { open = it }
    }

    private fun items(open: Int, done: Int = 0) = JSONObject().put("items", JSONArray().apply {
        repeat(open) { put(JSONObject().put("uid", "o$it").put("summary", "Item $it").put("status", "needs_action")) }
        repeat(done) { put(JSONObject().put("uid", "d$it").put("summary", "Done $it").put("status", "completed")) }
    })

    private val FirstReadPage.card get() = all().filterIsInstance<TodoListCardView>().single()
    private val FirstReadPage.waits get() = card.standIn.visibility == View.INVISIBLE
    private val FirstReadPage.reads get() = subscriptions("todo/item/subscribe")
    private fun FirstReadPage.answer(list: JSONObject) { reads.last { !it.ended }.event(list); idle() }
    private fun FirstReadPage.shows(text: String) = all(card).any { it is TextView && it.isShown && it.text.toString() == text }
    private val empty = "You have no to-do items!"

    @After fun close() { open?.close() }

    @Test fun nothingMovesAtAnyDensity() {
        for (density in FirstReadPage.DENSITIES) for (sections in listOf(false, true)) for (features in listOf(15, 0, TodoDelete)) {
            for (count in listOf(1, 3, 7)) {
                val p = page("$count", density = density, sections = sections, features = features, more = ""","title":"Home"""")
                p.idle(700)
                p.answer(items(count))
                assertEquals("$count at $density, sections $sections, features $features", 1, p.places.size)
                assertTrue(p.shows("Item 0"))
            }
        }
    }

    @Test fun anEmptyListKeepsTheRoomForItsMessage() {
        val p = page("0")
        assertFalse("not said before it's known", all(p).any { it == empty })
        p.answer(items(0))
        assertEquals(1, p.places.size)
        assertTrue(all(p).toString(), all(p).isNotEmpty())
    }

    private fun all(p: FirstReadPage) = p.all(p.card).filter { it is TextView && it.isShown }.map { (it as TextView).text.toString() }.filter { it.isNotEmpty() }.toList()

    @Test fun theRestWorksFromTheFirstFrameAndTheListWithTheAnswer() {
        val p = page("3", more = ""","title":"Shopping"""")
        assertTrue(p.shows("Shopping"))
        val field = p.all(p.card).filterIsInstance<android.widget.EditText>().single()
        assertTrue(field.isShown && field.isEnabled && field.requestFocus())
        assertFalse(p.card.actionsBlocked)
        assertTrue(p.waits)
        assertFalse("the menu of a list that isn't in", p.all(p.card.standIn).any { it.isShown || it.isImportantForAccessibility && it.isShown })
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.answer(items(3))
        assertFalse(p.waits || p.card.room.shows)
        assertEquals("one request", 1, p.reads.size)
        assertEquals(1, p.places.size)
    }

    @Test fun aWrongCountMovesOnce() {
        val p = page("3")
        p.store.putLocal(list("4"))
        p.idle()
        p.store.putLocal(list("5"))
        p.idle(200)
        assertEquals("a count that changes meanwhile moves nothing", 1, p.places.size)
        p.answer(items(5, done = 2))
        assertEquals(2, p.places.size)
    }

    @Test fun aLongListReservesFiftyRows() {
        val fifty = page("50").places.single()
        assertEquals(fifty, page("400").places.single())
        assertTrue(fifty < page("50").let { it.answer(items(60)); it.places.last() })
    }

    @Test fun anUnavailableListWaitsForNothing() {
        for (state in listOf("unavailable", "unknown")) {
            val p = page(state)
            p.idle(600)
            assertFalse(state, p.card.room.shows)
            assertTrue(all(p).isEmpty())
            p.store.putLocal(list("2"))
            p.idle()
            p.answer(items(2))
            assertEquals("$state: once, as its state is back", 2, p.places.size)
        }
    }

    @Test fun aListThatGoesAwayMeanwhileWaitsNoLonger() {
        val p = page("3")
        p.idle(600)
        p.store.putLocal(list("unavailable"))
        p.idle(600)
        assertFalse(p.card.room.shows)
        assertEquals(1, p.places.size)
    }

    @Test fun aRefusalLeavesTheListOutAndALaterAnswerStillShows() {
        val p = page("3")
        p.reads[0].failed(JSONObject().put("code", "not_found"))
        p.idle()
        assertTrue("the read after it may still answer", p.waits)
        assertEquals(1, p.places.size)
        p.reads[1].failed(JSONObject().put("code", "not_found"))
        p.idle()
        assertFalse(p.waits)
        assertEquals(2, p.places.size)
        assertEquals("nothing that says it's empty", emptyList<String>(), all(p))
        p.idle(31_000)
        assertTrue("asked again, so its room is back", p.waits)
        assertEquals(p.places.first(), p.places.last())
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.answer(items(3))
        assertTrue(p.shows("Item 2"))
    }

    @Test fun aListThatChangesAfterARefusalIsWaitedForAgain() {
        val p = page("3")
        p.reads[0].failed(JSONObject().put("code", "not_found"))
        p.idle()
        p.reads[1].failed(JSONObject().put("code", "not_found"))
        p.idle()
        assertFalse(p.waits)
        p.store.putLocal(list("4"))
        p.idle()
        assertEquals(3, p.reads.size)
        assertTrue(p.waits)
        p.answer(items(4))
        assertTrue(p.shows("Item 3"))
        assertFalse(p.waits)
    }

    /** The shapes are as large as the text they stand for, whatever the page's text size is. */
    @Test fun theShapesFollowTheTextSize() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun texts(variable: String, scale: String): List<Piece> {
            val catalog = ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(base = mapOf(variable to scale))))
            val ctx = VitroCardContext(context = activity, haBase = FakeHaServer.BASE, store = EntityStore(), theme = ThemeResolver.resolve(catalog, true, "Large"),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} })
            val rows = TodoFirstRead.StandInRows(ctx, 2, 48f).apply { layout(0, 0, 480, 96) }
            return rows.shapes().filterIndexed { i, _ -> i % 2 == 1 }
        }
        val usual = texts("ha-font-size-scale", "1")
        for (variable in listOf("ha-font-size-scale", "vitro-font-scale")) for ((a, b) in usual.zip(texts(variable, "1.5"))) {
            assertEquals(a.width * 1.5f, b.width, 0.6f)
            assertEquals(a.height * 1.5f, b.height, 0.1f)
        }
        assertEquals(108f, usual[0].width, 0.6f)
    }

    @Test fun theReadAfterARefusalFillsTheSameRoom() {
        val p = page("3")
        p.reads[0].failed(JSONObject().put("code", "timeout"))
        p.idle()
        p.answer(items(3))
        assertEquals(1, p.places.size)
        assertFalse(p.waits)
    }

    @Test fun aLostConnectionKeepsTheRoomAndLaterTheList() {
        val p = page("3")
        p.watchers.toList().forEach { it(false) }
        p.idle(20_000)
        assertTrue(p.waits)
        assertEquals(1, p.places.size)
        p.watchers.toList().forEach { it(true) }
        p.answer(items(3))
        assertEquals(1, p.places.size)
        // Back on the page later: the list it had stays until the new one is in.
        p.root.removeView(p.page)
        p.idle()
        p.root.addView(p.page)
        p.idle()
        p.idle(600)
        assertTrue(p.shows("Item 0"))
        assertFalse(p.waits || p.card.room.shows)
        assertEquals(1, p.places.distinct().size)
    }

    @Test fun reattachingBeforeTheAnswerWaitsForTheNewSubscription() {
        val p = page("2")
        val card = p.card
        val old = p.reads.single()
        p.idle(100)
        p.root.removeView(p.page)
        assertTrue(old.ended)
        assertFalse(card.room.shows)
        p.root.addView(p.page)
        old.event(items(4))
        p.idle(200)
        assertTrue(card === p.card && p.waits)
        assertFalse(card.room.shows)
        p.idle(400)
        assertTrue(card.room.shows)
        p.answer(items(2))
        assertTrue(p.shows("Item 1"))
        assertFalse(card.room.shows)
        assertEquals(1, p.places.size)
    }

    @Test fun aLateListStillFindsItsRoom() {
        val p = page("3")
        p.idle(60_000)
        assertTrue(p.waits && p.card.room.shows)
        p.answer(items(3))
        assertEquals(1, p.places.size)
    }

    private fun FirstReadPage.add(text: String) {
        card.draft = text
        all(card).filterIsInstance<android.widget.EditText>().single().onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
    }

    @Test fun anItemAddedBeforeTheListIsInArrivesWithIt() {
        for (wait in listOf(0L, 600L)) {
            val p = page("2")
            p.idle(wait)
            p.add("Milk")
            assertEquals(listOf("add_item"), p.services.map { it.first })
            assertEquals("sent, and nothing moved for it", 1, p.places.size)
            assertTrue(p.waits)
            // Refused: the text is back for another try.
            p.services.single().second(false)
            p.idle()
            assertEquals("Milk", p.card.draft)
            p.answer(items(2))
            assertEquals(1, p.places.size)
        }
    }

    @Test fun addingToAnEmptyListMovesNothingUntilTheAnswer() {
        val p = page("0")
        p.idle(600)
        p.add("Item 0")
        p.services.single().second(true)
        p.store.putLocal(list("1"))
        p.idle()
        assertTrue(p.waits)
        assertEquals(1, p.places.size)
        p.answer(items(1))
        assertTrue(p.shows("Item 0"))
        assertEquals(2, p.places.size)
    }

    @Test fun anItemAddedDuringTheReadAfterARefusalAsksAgain() {
        val p = page("2")
        p.reads[0].failed(JSONObject().put("code", "timeout"))
        p.idle()
        p.add("Milk")
        // The read under way is from before the change: its answer no longer counts.
        p.reads[1].event(items(2))
        p.idle()
        assertTrue(p.waits)
        p.services.single().second(true)
        p.idle()
        assertEquals(3, p.reads.size)
        p.answer(items(3))
        assertTrue(p.shows("Item 2"))
        assertFalse(p.waits)
    }

    @Test fun aHiddenCardAsksNothingAndHoldsNoTimer() {
        val p = page("3", more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        p.idle(20_000)
        assertTrue(p.reads.isEmpty())
        assertFalse(p.card.room.shows)
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle()
        assertEquals(1, p.reads.size)
        assertFalse(p.card.room.shows)
        p.idle(600)
        assertTrue(p.card.room.shows)
        val at = p.below()
        p.answer(items(3))
        assertEquals(at, p.below())
    }

    @Test fun earlierReleasesAndAnUnknownOneAreAsBefore() {
        for (version in listOf("2026.10.0", "2026.11.3", "2026.12.4", null)) {
            val p = page("3", version)
            p.idle(600)
            assertFalse(p.card.room.shows)
            assertEquals(View.VISIBLE, p.card.standIn.visibility)
            assertEquals("$version says it's empty meanwhile", 1, all(p).size)
            p.answer(items(3))
            assertEquals(2, p.places.size)
        }
    }

    private companion object {
        /** A list that only deletes: its rows are taller. */
        const val TodoDelete = 2
    }
}
