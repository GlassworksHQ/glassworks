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
import dev.glassworks.engine.vitro.cards.TodoDueClock
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.util.TimeZone

/** Items without a status (#3691), the delete button (#3690) and due lines that follow the clock (#3689). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TodoStatusAndDueTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<JSONObject>()
    private var answer = true
    private var now = Instant.parse("2026-12-23T22:00:00Z").toEpochMilli()

    @Before fun utc() { HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") } }

    @After fun reset() { HaLocale.deviceTimeZone = { TimeZone.getDefault() } }

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Time passes: the clock and the main thread's timers. */
    private fun pass(ms: Long) { now += ms; idle(ms) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(features: Int, items: JSONArray, version: String = "2026.12.0", tap: String = "toggle"): TodoListCardView {
        store.putLocal(EntityState("todo.chores", "2", mapOf("supported_features" to features, "friendly_name" to "Chores")))
        val ctx = testContext(activity, store, session = testSession(
            store, now = { now }, haConfig = { JSONObject().put("version", version) },
            callWs = { msg, done -> if (msg.optString("type") == "call_service") { calls += msg; done(answer, null, null) } else done(false, null, null) },
            subscribeWs = { msg, onEvent, _ -> if (msg.optString("type") == "todo/item/subscribe") onEvent(JSONObject().put("items", items)); ({ }) },
        ))
        val card = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores", "item_tap_action": "$tap"}""")))
        activity.setContentView(card)
        idle(200)
        return card
    }

    private fun item(uid: String, status: String?, due: String? = null) =
        JSONObject().put("uid", uid).put("summary", "Item $uid").put("status", status ?: JSONObject.NULL).put("due", due ?: JSONObject.NULL)

    private fun texts(card: View) = all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun word(key: String) = HaText.ui("ui.panel.lovelace.cards.todo-list.$key")

    private fun row(card: View, uid: String) = all(card).filterIsInstance<TodoItemRow>().first { r -> all(r).any { (it as? TextView)?.text?.toString() == "Item $uid" } }

    private fun deletes(card: View) = all(card).filter { it.contentDescription == word("delete_item") }

    @Test
    fun anItemWithoutAStatusIsBetweenTheOthersAndATapMakesItActive() {
        val card = card(4, JSONArray().put(item("a", "completed")).put(item("b", null)).put(item("c", "needs_action")))
        assertEquals(listOf(word("unchecked_items"), "Item c", word("no_status_items"), "Item b", word("checked_items"), "Item a"), texts(card).filter { it != word("add_item") })
        row(card, "b").performClick()
        idle()
        val data = calls.single().getJSONObject("service_data")
        assertEquals("update_item", calls.single().getString("service"))
        assertEquals(mapOf("entity_id" to "todo.chores", "item" to "b", "status" to "needs_action", "rename" to "Item b"), data.keys().asSequence().associateWith { data.get(it) })
        assertEquals("it's active at once", listOf(word("unchecked_items"), "Item b", "Item c"), texts(card).filter { it != word("add_item") }.take(3))
        row(card, "c").performClick()
        assertEquals("completed", calls.last().getJSONObject("service_data").getString("status"))
    }

    @Test
    fun noUncheckedItemsShowsOnlyWhenBothSectionsAreEmpty() {
        assertTrue(word("no_unchecked_items") !in texts(card(4, JSONArray().put(item("b", null)))))
        assertTrue(word("no_unchecked_items") in texts(card(4, JSONArray().put(item("a", "completed")))))
    }

    @Test
    fun aListThatOnlyDeletesHasAButtonOnEachRowThatRemovesItAtOnce() {
        val card = card(2, JSONArray().put(item("a", "completed")).put(item("c", "needs_action", "2026-12-25")))
        assertEquals(2, deletes(card).size)
        val button = deletes(row(card, "c")).single()
        val dp = activity.resources.displayMetrics.density
        assertEquals("48 px each way", listOf(48f * dp, 48f * dp), listOf(button.width.toFloat(), button.height.toFloat()))
        button.performClick()
        idle()
        assertEquals("remove_item", calls.single().getString("service"))
        assertEquals("""{"entity_id":"todo.chores","item":["c"]}""", calls.single().getJSONObject("service_data").toString())
        assertTrue("Item c" !in texts(card))
        for (f in listOf(6, 4, 0)) assertEquals("features $f", 0, deletes(card(f, JSONArray().put(item("c", "needs_action")))).size)
    }

    @Test
    fun aRefusedDeleteBringsTheItemBack() {
        val card = card(2, JSONArray().put(item("c", "needs_action")))
        answer = false
        deletes(card).single().performClick()
        idle()
        assertTrue("Item c" in texts(card))
    }

    private fun due(card: View) = texts(card).last()

    @Test
    fun aDueLineFollowsTheClockOnEveryRelease() {
        for (version in listOf("2026.12.0", "2026.10.0")) {
            now = Instant.parse("2026-12-23T22:00:00Z").toEpochMilli()
            val timed = card(4, JSONArray().put(item("a", "needs_action", "2026-12-23T22:05:00Z")), version)
            assertEquals("$version", "In 5 minutes", due(timed))
            pass(61_000)
            assertEquals("$version", "In 4 minutes", due(timed))
            val dated = card(4, JSONArray().put(item("a", "needs_action", "2026-12-23")), version)
            assertEquals(word("today"), due(dated))
            val color = all(dated).filterIsInstance<TextView>().last { it.isShown }.currentTextColor
            pass(2 * 3_600_000L + 2_000)
            assertTrue("$version past midnight", due(dated) != word("today"))
            assertTrue("$version overdue", color != all(dated).filterIsInstance<TextView>().last { it.isShown }.currentTextColor)
        }
    }

    @Test
    fun theNextChangeIsTheSoonestOfTheMinuteTheDeadlineAndMidnight() {
        fun next(vararg due: String?) = TodoDueClock.nextChange(due.mapIndexed { i, d -> TodoItem("$i", "x", false, due = d) }, now)
        // Due at 23:59:59.999, a millisecond before midnight.
        assertEquals("today: a second past it", 2 * 3_600_000L + 999, next("2026-12-23"))
        assertEquals("a relative time: each minute", 60_000L, next("2026-12-25"))
        assertEquals("under a minute: each second", 1_000L, next("2026-12-23T22:00:30Z"))
        assertEquals("a second past the deadline", 60_000L, next("2026-12-23T22:01:10Z"))
    }

    @Test
    fun aListWithoutDueDatesOrOffScreenRunsNoTimer() {
        fun waiting() = shadowOf(Looper.getMainLooper()).let { it.idle(); it.nextScheduledTaskTime }
        card(4, JSONArray().put(item("a", "needs_action")))
        assertEquals("no due line", Duration.ZERO, waiting())
        card(4, JSONArray().put(item("a", "needs_action", "2026-12-23T22:05:00Z")))
        assertTrue("a due line", waiting() > Duration.ZERO)
        activity.setContentView(View(activity))
        assertEquals("the card is gone", Duration.ZERO, waiting())
    }
}
