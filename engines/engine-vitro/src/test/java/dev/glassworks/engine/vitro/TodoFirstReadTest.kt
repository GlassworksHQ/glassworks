/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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

    @Test fun theSlotEndsWithTheAnswerAndNothingInItCanBeReached() {
        val p = page("3")
        assertNotNull(p.card.loadingSlot)
        assertEquals(View.INVISIBLE, p.card.standIn.visibility)
        p.answer(items(3))
        assertNull(p.card.loadingSlot)
        assertEquals(View.VISIBLE, p.card.standIn.visibility)
        assertEquals("one request", 1, p.reads.size)
        assertTrue("no connection watch left", p.watchers.isEmpty())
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
            assertNull(state, p.card.loadingSlot)
            assertTrue(all(p).isEmpty() || all(p) == listOf(empty).minus(empty))
            p.store.putLocal(list("2"))
            p.idle()
            p.answer(items(2))
            assertEquals("$state: once, as its state is back", 2, p.places.size)
        }
    }

    @Test fun aListThatGoesAwayMeanwhileShowsTheCard() {
        val p = page("3")
        p.store.putLocal(list("unavailable"))
        p.idle()
        assertNull(p.card.loadingSlot)
        assertEquals(1, p.places.size)
    }

    @Test fun aRefusalLeavesTheListOutAndALaterAnswerStillShows() {
        val p = page("3")
        p.reads[0].failed(JSONObject().put("code", "not_found"))
        p.idle()
        assertNotNull("the read after it may still answer", p.card.loadingSlot)
        assertEquals(1, p.places.size)
        p.reads[1].failed(JSONObject().put("code", "not_found"))
        p.idle()
        assertNull(p.card.loadingSlot)
        assertEquals(2, p.places.size)
        assertEquals("nothing that says it's empty", emptyList<String>(), all(p))
        p.idle(31_000)
        p.answer(items(3))
        assertTrue(p.shows("Item 2"))
    }

    @Test fun theReadAfterARefusalFillsTheSameRoom() {
        val p = page("3")
        p.reads[0].failed(JSONObject().put("code", "timeout"))
        p.idle()
        p.answer(items(3))
        assertEquals(1, p.places.size)
        assertNull(p.card.loadingSlot)
    }

    @Test fun aLostConnectionKeepsTheRoomAndLaterTheList() {
        val p = page("3")
        p.watchers.toList().forEach { it(false) }
        p.idle()
        assertNull(p.card.loadingSlot)
        assertEquals(1, p.places.size)
        p.watchers.toList().forEach { it(true) }
        p.answer(items(3))
        assertEquals(1, p.places.size)
        // Back on the page later: the list it had stays until the new one is in.
        p.root.removeView(p.page)
        p.idle()
        p.root.addView(p.page)
        p.idle()
        assertTrue(p.shows("Item 0"))
        assertNull(p.card.loadingSlot)
        assertEquals(1, p.places.distinct().size)
    }

    @Test fun afterTenSecondsTheCardShowsWithoutItsList() {
        val p = page("3")
        p.idle(9_900)
        assertNotNull(p.card.loadingSlot)
        p.idle(200)
        assertNull(p.card.loadingSlot)
        p.answer(items(3))
        assertEquals(1, p.places.size)
    }

    @Test fun anItemAddedBeforeTheListIsInArrivesWithIt() {
        val p = page("2")
        p.idle(10_100)
        p.card.draft = "Milk"
        p.all(p.card).filterIsInstance<TextView>().first { it is android.widget.EditText }.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        p.idle()
        assertEquals(listOf("add_item"), p.services.map { it.first })
        assertEquals("sent, and nothing moved for it", 1, p.places.size)
        // Refused: the text is back for another try.
        p.services.single().second(false)
        p.idle()
        assertEquals("Milk", p.card.draft)
        p.answer(items(2))
        assertEquals(1, p.places.size)
    }

    @Test fun aHiddenCardAsksNothingAndHoldsNoTimer() {
        val p = page("3", more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        p.idle(20_000)
        assertTrue(p.reads.isEmpty())
        assertTrue(p.watchers.isEmpty())
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle()
        assertEquals(1, p.reads.size)
        assertNotNull(p.card.loadingSlot)
        val at = p.below()
        p.answer(items(3))
        assertEquals(at, p.below())
    }

    @Test fun earlierReleasesAndAnUnknownOneAreAsBefore() {
        for (version in listOf("2026.10.0", "2026.11.3", "2026.12.4", null)) {
            val p = page("3", version)
            assertNull(p.card.loadingSlot)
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
