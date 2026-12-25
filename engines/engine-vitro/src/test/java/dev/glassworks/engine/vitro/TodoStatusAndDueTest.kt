/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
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
import dev.glassworks.engine.vitro.ui.HaCheckbox
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private lateinit var main: Handler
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
            callServiceThen = { domain, service, data, _, done ->
                calls += JSONObject().put("domain", domain).put("service", service).put("service_data", data)
                done(answer)
            },
            subscribeWs = { msg, onEvent, _ -> if (msg.optString("type") == "todo/item/subscribe") onEvent(JSONObject().put("items", items)); ({ }) },
        ))
        main = ctx.main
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
    fun talkBackHearsThatAnItemHasNoStatus() {
        for (tap in listOf("toggle", "edit")) {
            val card = card(4, JSONArray().put(item("b", null)).put(item("c", "needs_action")), tap = tap)
            fun said(uid: String) = all(row(card, uid)).map { it.createAccessibilityNodeInfo() }.first { it.isCheckable }
            assertEquals("$tap: no status", word("no_status_items"), said("b").stateDescription?.toString())
            assertNull("$tap: to do", said("c").stateDescription)
        }
    }

    @Test
    fun aRefusedDeleteComesBackAfterALaterOneWithNoLiveList() {
        store.putLocal(EntityState("todo.chores", "3", mapOf("supported_features" to 2)))
        val answers = mutableListOf<(Boolean) -> Unit>()
        val reads = mutableListOf<(JSONObject) -> Unit>()
        val ctx = testContext(activity, store, session = testSession(
            store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.0") },
            callServiceThen = { _, _, _, _, done -> answers += done },
            // The live subscription is refused; every read after it answers when the test says.
            subscribeWs = { _, onEvent, onError -> if (reads.isEmpty()) onError(JSONObject()); reads += onEvent; ({ }) },
        ))
        fun list(vararg uids: String) = JSONObject().put("items", JSONArray(uids.map { item(it, "needs_action") }))
        val card = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores"}""")))
        activity.setContentView(card)
        idle(100)
        reads.last()(list("a", "b", "c"))
        idle(100)
        for (uid in listOf("a", "b")) { deletes(row(card, uid)).single().performClick(); pass(600) }
        answers[0](false)
        idle()
        deletes(row(card, "c")).single().performClick()
        reads.last()(list("a", "b", "c"))
        idle()
        assertTrue("that read is older than the last delete", "Item a" !in texts(card))
        answers[1](true)
        answers[2](true)
        idle()
        reads.last()(list("a"))
        idle()
        assertTrue("the refused one is back", "Item a" in texts(card))
    }

    @Test
    fun anAnswerAfterTheCardWentStartsNoReadAndItsListIsRightWhenItsBack() {
        for (accepted in listOf(true, false)) {
            store.putLocal(EntityState("todo.chores", "2", mapOf("supported_features" to 2)))
            val answers = mutableListOf<(Boolean) -> Unit>()
            val reads = mutableListOf<(JSONObject) -> Unit>()
            val ctx = testContext(activity, store, session = testSession(
                store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.0") },
                callServiceThen = { _, _, _, _, done -> answers += done },
                // The live subscription is refused; every read after it answers when the test says.
                subscribeWs = { _, onEvent, onError -> if (reads.isEmpty()) onError(JSONObject()); reads += onEvent; ({ }) },
            ))
            fun list(vararg uids: String) = JSONObject().put("items", JSONArray(uids.map { item(it, "needs_action") }))
            val card = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores"}""")))
            activity.setContentView(card)
            idle(100)
            reads.last()(list("a", "b"))
            idle(100)
            deletes(row(card, "a")).single().performClick()
            idle()
            activity.setContentView(View(activity))
            val before = reads.size
            answers.single()(accepted)
            idle()
            assertEquals("accepted $accepted: no read off the screen", before, reads.size)
            activity.setContentView(card)
            idle(100)
            assertTrue("accepted $accepted: it reads when it's back", reads.size > before)
            reads.last()(if (accepted) list("b", "c") else list("a", "b", "c"))
            idle(100)
            assertEquals("accepted $accepted", if (accepted) listOf("Item b", "Item c") else listOf("Item a", "Item b", "Item c"), texts(card).filter { it.startsWith("Item ") })
        }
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
        // `hass.callService`: the session's call is the one that shows HA's toast when it's refused.
        assertEquals("todo", calls.single().getString("domain"))
    }

    /** A finger at [x], [y] on the window. */
    private fun tap(card: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(t, t + 20, a, x, y, 0)
            card.rootView.dispatchTouchEvent(e)
            e.recycle()
        }
        idle(150)
    }

    private fun middle(v: View) = IntArray(2).also { v.getLocationInWindow(it) }.let { it[0] + v.width / 2f to it[1] + v.height / 2f }

    private fun sent() = calls.map { it.getJSONObject("service_data").get("item").toString() }

    private fun list(status: String?) = JSONArray(listOf("a", "b", "c", "d").map { item(it, status) })

    @Test
    fun aDoubleTapOnDeleteRemovesOneItem() {
        for (version in listOf("2026.12.0", "2026.11.0")) {
            calls.clear()
            val card = card(2, list("needs_action"), version)
            val (x, y) = middle(deletes(card)[1])
            // The third is 450 ms after the first, but 150 after the second.
            repeat(4) { tap(card, x, y) }
            assertEquals(version, listOf("""["b"]"""), sent())
            idle(500)
            tap(card, x, y)
            assertEquals("$version: a tap of its own", listOf("""["b"]""", """["c"]"""), sent())
        }
    }

    @Test
    fun aDoubleTapOnACheckboxChecksOneItem() {
        for (tap in listOf("toggle", "edit")) {
            calls.clear()
            val card = card(4, list("needs_action"), tap = tap)
            val at = all(card).filterIsInstance<HaCheckbox>().filter { it.isShown }.map { middle(it) }
            repeat(3) { tap(card, at[1].first, at[1].second) }
            assertEquals(tap, listOf("b"), sent())
            tap(card, at[0].first, at[0].second)
            tap(card, at[1].first, at[1].second)
            assertEquals("$tap: another item at once", listOf("b", "a", "d"), sent())
        }
    }

    @Test
    fun anItemWithoutAUidIsShownAndTakesNoChange() {
        fun twins() = JSONArray(List(2) { JSONObject().put("uid", JSONObject.NULL).put("summary", "Item milk").put("status", if (it == 0) "needs_action" else "completed") })
        for (tap in listOf("toggle", "edit")) for (features in listOf(2, 4, 6)) {
            val card = card(features, twins(), tap = tap)
            assertEquals(2, texts(card).count { it == "Item milk" })
            for (v in all(card).filter { it is TodoItemRow || it is HaCheckbox } + deletes(card)) {
                val (x, y) = middle(v)
                tap(card, x, y)
                v.performClick()
                idle(600)
            }
            assertEquals("$tap, features $features", emptyList<String>(), sent())
            assertNull(card.editDialog)
        }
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
        assertEquals("today: each minute", 60_000L, next("2026-12-23"))
        assertEquals("nothing due: a second past midnight", 2 * 3_600_000L + 1_000, next(null))
        assertEquals("a relative time: each minute", 60_000L, next("2026-12-25"))
        assertEquals("under a minute: each second", 1_000L, next("2026-12-23T22:00:30Z"))
        assertEquals("a second past the deadline", 60_000L, next("2026-12-23T22:01:10Z"))
    }

    @Test
    fun aListWithoutDueDatesOrOffScreenRunsNoTimer() {
        // The card's own timer, not the main thread's next one: a dashboard an earlier test left can post there too (#4340).
        fun waiting(card: TodoListCardView): Boolean { idle(0); return main.hasCallbacks(card.dueClock.tick) }
        assertFalse("no due line", waiting(card(4, JSONArray().put(item("a", "needs_action")))))
        val due = card(4, JSONArray().put(item("a", "needs_action", "2026-12-23T22:05:00Z")))
        assertTrue("a due line", waiting(due))
        activity.setContentView(View(activity))
        assertFalse("the card is gone", waiting(due))
    }
}
