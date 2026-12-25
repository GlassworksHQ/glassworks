/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DueRow
import dev.glassworks.engine.vitro.cards.TodoHandle
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The to-do card's reorder mode (#3587): what a drag moves, what Home Assistant is told and when, and what ends it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w600dp-h800dp-mdpi")
class TodoReorderTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val sent = ArrayList<JSONObject>()
    /** Frames as on a screen: at none at all, what runs once a frame would run forever at the same moment. */
    @Before fun frames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private val answers = ArrayDeque<(Boolean, Any?, JSONObject?) -> Unit>()
    private val lists = ArrayList<(JSONObject) -> Unit>()
    private val toasts = ArrayList<HaToast>()
    private lateinit var card: TodoListCardView
    private lateinit var page: ScrollView
    private var version = "2026.12.2"
    private var connection: Int? = 1

    private fun item(uid: String, status: String? = "needs_action", more: String = "") =
        JSONObject("""{"uid": "$uid", "summary": "Item $uid" $more}""").put("status", status ?: JSONObject.NULL)

    private fun list(items: List<JSONObject>) = JSONObject().put("items", JSONArray(items))
    private fun plain(vararg uids: String) = list(uids.map { item(it) })
    private fun state(value: String = "3", features: Int = 15) =
        store.putLocal(EntityState("todo.chores", value, mapOf("friendly_name" to "Chores", "supported_features" to features)))

    private fun show(items: JSONObject, config: String = "{}", height: Int = 700, features: Int = 15) {
        state(features = features)
        val ctx = testContext(activity, session = testSession(store = store, haConfig = { JSONObject().put("version", version) },
            showToast = { toasts += it }, callWs = { msg, done -> sent += msg; answers += done }, connection = { connection },
            subscribeWs = { _, onEvent, _ -> lists += onEvent; { lists -= onEvent } }))
        card = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject(config).put("type", "todo-list").put("entity", "todo.chores")))
        page = ScrollView(activity).apply { addView(card, FrameLayout.LayoutParams(-1, -2)) }
        activity.setContentView(FrameLayout(activity).apply { addView(page, FrameLayout.LayoutParams(400, height)) })
        idle()
        comes(items)
    }

    private fun idle(ms: Long = 60) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun comes(items: JSONObject) { lists.toList().forEach { it(items) }; idle() }
    private fun all(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }
    private val handles get() = all(card).filterIsInstance<TodoHandle>().filter { it.isShown }.toList()
    private fun handle(uid: String) = handles.single { it.uid == uid }
    private val texts get() = all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private val names get() = texts.filter { it.startsWith("Item ") }.map { it.removePrefix("Item ") }

    private fun menu(vararg words: String) {
        val label = if ("Active" in texts) "Active menu" else all(card).first { it.isShown && it.contentDescription?.endsWith(" menu") == true }.contentDescription
        all(card).first { it.isShown && it.contentDescription == label }.performClick()
        idle()
        val row = activity.shownDropdown().dropdownRows().first()
        assertTrue("${words.toList()}", words.isEmpty() || all(row).filterIsInstance<TextView>().any { it.text.toString() == words[0] })
        row.performClick()
        idle()
    }

    private var downAt = 0L
    private var finger = 0f
    private fun touch(v: View, action: Int, y: Float) {
        if (action == MotionEvent.ACTION_DOWN) downAt = SystemClock.uptimeMillis()
        finger = y
        val at = IntArray(2).also(page::getLocationOnScreen)
        val spot = IntArray(2).also(v::getLocationOnScreen)
        // Through the page, as Android sends it: whoever may take a scroll gets the chance.
        MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, spot[0] + v.width / 2f, y, 0).let {
            it.offsetLocation(-at[0].toFloat(), -at[1].toFloat()) // its place on the screen stays (`rawY`)
            page.dispatchTouchEvent(it)
            it.recycle()
        }
    }

    private fun middle(v: View) = IntArray(2).also(v::getLocationOnScreen)[1] + v.height / 2f
    private fun press(uid: String): TodoHandle = handle(uid).also { touch(it, MotionEvent.ACTION_DOWN, middle(it)) }
    private fun drag(h: View, by: Float) {
        val from = finger
        for (i in 1..6) { touch(h, MotionEvent.ACTION_MOVE, from + by * i / 6); idle(16) }
    }
    private fun drop(h: View) { touch(h, MotionEvent.ACTION_UP, finger); idle() }
    private fun move(uid: String, rows: Float) { val h = press(uid); drag(h, rows * h.height); drop(h) }

    private fun JSONObject.told() = listOf(getString("type"), getString("entity_id"), getString("uid"), opt("previous_uid"))
    private fun told(uid: String, above: String?) = listOf("todo/item/move", "todo.chores", uid, above)
    private fun answer(ok: Boolean = true, message: String? = null) {
        answers.removeFirst()(ok, null, message?.let { JSONObject().put("code", "failed").put("message", it) })
        idle()
    }

    @Test fun theModeIsHomeAssistants() {
        show(list(listOf(item("a"), item("x", null), item("b"), item("d", "completed"))))
        assertEquals("apart before", listOf("a", "b", "x", "d"), names)
        assertEquals(0, handles.size)
        menu("Reorder items")
        assertTrue("$texts", "Reorder items" in texts && "Active" !in texts && "No status" !in texts)
        assertEquals("one list in Home Assistant's order, the done ones under it", listOf("a", "x", "b", "d"), names)
        assertEquals("each that isn't done", listOf("a", "x", "b"), handles.map { it.uid })
        assertEquals("48 px each way", listOf(48 to 48), handles.map { it.width to it.height }.distinct())
        assertTrue("the whole row's height", handles.all { it.height == (it.parent as View).height })
        val tops = handles.map { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
        assertEquals("one right after the other", tops.drop(1), tops.zip(handles) { y, h -> y + h.height }.dropLast(1))
        menu("Exit reorder mode")
        assertEquals(listOf("a", "b", "x", "d"), names)
        assertEquals(0, handles.size)
        assertEquals("nothing was sent", 0, sent.size)
    }

    @Test fun aRowGoesWhereItIsLetGo() {
        for (v in listOf("2026.12.2", "2026.11.0")) {
            version = v
            for ((what, uid, rows, order, above) in listOf(
                Case("down one", "a", 1f, "bacd", "b"), Case("to the end", "a", 9f, "bcda", "d"), Case("up two", "c", -2f, "cabd", null),
                Case("into the middle", "d", -2f, "adbc", "a"), Case("less than half a row", "b", 0.4f, "abcd", "-"),
            )) {
                sent.clear(); answers.clear(); lists.clear()
                show(plain("a", "b", "c", "d"))
                menu()
                move(uid, rows)
                assertEquals("$v, $what", order.map { "$it" }, names)
                assertEquals("$v, $what", if (above == "-") emptyList() else listOf(told(uid, above)), sent.map { it.told() })
            }
        }
    }

    private data class Case(val what: String, val uid: String, val rows: Float, val order: String, val above: String?)

    @Test fun onlyTheHandleDragsAndTheRestScrollsAndTicks() {
        show(list((1..40).map { item("$it") }))
        menu()
        val row = handle("3").parent as ViewGroup
        val y = middle(row)
        touch(row, MotionEvent.ACTION_DOWN, y)
        for (i in 1..6) { touch(row, MotionEvent.ACTION_MOVE, y - 20f * i); idle(16) }
        touch(row, MotionEvent.ACTION_UP, y - 120f)
        assertTrue("the page scrolls", page.scrollY > 60)
        assertEquals(0, sent.size)
        page.scrollTo(0, 0)
        idle(3000)
        page.scrollTo(0, 0)
        val h = press("3")
        drag(h, 60f)
        assertEquals("not by the handle", 0, page.scrollY)
        touch(h, MotionEvent.ACTION_CANCEL, finger)
        assertTrue("a canceled touch puts it back", (0 until 5).all { handles[it].uid == "${it + 1}" && (handles[it].parent as View).translationY == 0f })
        assertEquals(0, sent.size)
    }

    @Test fun aDragStartsInAnyDirection() {
        show(plain("a", "b"))
        menu()
        val h = handle("a")
        val row = h.parent as View
        fun at(action: Int, x: Float) = MotionEvent.obtain(0, 0, action, x, 10f, 0).let { h.onTouchEvent(it); it.recycle() }
        at(MotionEvent.ACTION_DOWN, 10f)
        at(MotionEvent.ACTION_MOVE, 12f)
        assertEquals("a tap that trembles", 0f, row.elevation)
        at(MotionEvent.ACTION_MOVE, 40f)
        assertTrue("sideways", row.elevation > 0f)
        at(MotionEvent.ACTION_UP, 40f)
        assertEquals("let go in its place", 0f to 0, row.elevation to sent.size)
    }

    @Test fun rowsOfOtherHeightsMakeRoomForItsOwn() {
        show(list(listOf(item("a", more = """, "description": "Two\\n\\nlines"""") , item("b"), item("c"))))
        menu()
        val tall = (handle("a").parent as View).height
        val low = (handle("b").parent as View).height
        assertTrue("$tall, $low", tall > low + 10)
        val h = press("a")
        val b = handle("b").parent as View
        val c = handle("c").parent as View
        drag(h, low * 0.7f)
        idle(200)
        assertEquals(-tall.toFloat() to 0f, b.translationY to c.translationY)
        drag(h, low.toFloat())
        idle(200)
        assertEquals(-tall.toFloat() to -tall.toFloat(), b.translationY to c.translationY)
        drop(h)
        assertEquals(listOf("b", "c", "a"), names)
    }

    /** #4355: a new animation for every row, each time the dragged one passes another, cost an S1 frames. */
    @Test fun onlyTheRowThatIsPassedMoves() {
        show(plain("a", "b", "c", "d"))
        menu()
        val h = press("a")
        drag(h, h.height.toFloat())
        idle(300)
        val rows = handles.map { it.parent as View }
        val (b, c, d) = rows.drop(1)
        assertEquals(listOf(-h.height.toFloat(), 0f, 0f), listOf(b, c, d).map { it.translationY })
        // Whatever starts an animation for a row takes these places away.
        b.translationY = -1f; d.translationY = 1f
        drag(h, h.height.toFloat())
        idle(300)
        assertEquals("c makes room, the others are left alone", listOf(-1f, -h.height.toFloat(), 1f), listOf(b, c, d).map { it.translationY })
        drag(h, -2f * h.height)
        idle(300)
        assertEquals("and both go back", listOf(0f, 0f), listOf(b, c).map { it.translationY })
        drop(h)
        assertEquals(0, sent.size)
    }

    /** #4355: thirty rows built anew after each move, and once more with Home Assistant's list, stop an S1 for 160 ms each time. */
    @Test fun onlyAChangedRowIsBuiltAnewWhileTheModeIsOn() {
        val long = { uid: String -> item(uid, more = """, "description": "Two\\n\\nlines", "due": "2026-11-20"""") }
        for (v in listOf("2026.12.2", "2026.11.0")) {
            version = v
            sent.clear(); answers.clear(); lists.clear()
            show(list(listOf(item("a"), long("b"), item("c"), long("d"), item("e", "completed"))))
            val plain = all(card).toList().size
            menu()
            fun rows() = handles.associate { it.uid to it.parent as View }
            val before = rows()
            move("a", 9f)
            assertEquals(listOf("b", "c", "d", "a"), handles.map { it.uid })
            assertEquals("$v: let go", before, rows())
            comes(list(listOf(long("b"), item("c"), long("d"), item("a"), item("e", "completed"))))
            answer()
            assertEquals("$v: Home Assistant's list", before, rows())
            comes(list(listOf(long("b"), item("c", more = """, "due": "2026-11-21""""), long("d"), item("new"), item("a"), item("e", "completed"))))
            val after = rows()
            assertEquals("$v: c changed", setOf("b", "d", "a"), after.filter { (uid, row) -> before[uid] === row }.keys)
            assertEquals(listOf("b", "c", "d", "new", "a"), handles.map { it.uid })
            fun places() = handles.map { h -> (h.parent as View).run { Triple(h.uid, top, height) } } + Triple("card", 0, card.height)
            val kept = places()
            val words = texts
            // The same list on a card of its own, every row new.
            lists.clear()
            show(list(listOf(long("b"), item("c", more = """, "due": "2026-11-21""""), long("d"), item("new"), item("a"), item("e", "completed"))))
            menu()
            assertEquals("$v: as if built anew", places() to texts, kept to words)
            menu("Exit reorder mode")
            assertTrue("$v: no row is left behind", all(card).toList().size > plain && names == listOf("b", "c", "d", "new", "a", "e"))
        }
    }

    @Test fun aKeptRowGoesWithWhatItShowed() {
        show(plain("a", "b"))
        menu()
        val before = handles.map { it.parent }
        state("unavailable")
        idle()
        assertTrue("grey", handles.none { h -> h.isEnabled || h.parent in before })
        state()
        idle()
        assertTrue(handles.all { it.isEnabled })
        assertEquals("one row for each", listOf("a", "b"), handles.map { it.uid })
    }

    @Test fun aFrameOfADragLaysNothingOut() {
        show(plain("a", "b", "c", "d"))
        menu()
        val h = press("a")
        drag(h, 30f)
        var laidOut = 0
        for (v in all(card)) v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut++ }
        drag(h, 80f)
        assertEquals(0, laidOut)
        assertFalse(card.isLayoutRequested)
        drop(h)
    }

    @Test fun aListThatChangesDuringADragWaitsAndCounts() {
        show(plain("a", "b", "c", "d"))
        menu()
        var h = press("a")
        drag(h, 2.2f * h.height)
        // c, the one above the place, and b go meanwhile; e comes.
        comes(plain("a", "d", "e"))
        assertEquals("the rows stay under the finger", listOf("a", "b", "c", "d"), names)
        drop(h)
        assertEquals("nothing is left above it", listOf(told("a", null)), sent.map { it.told() })
        assertEquals(listOf("a", "d", "e"), names)
        answer()
        h = press("e")
        drag(h, -1.2f * h.height)
        comes(plain("a", "d"))
        drop(h)
        assertEquals("the dragged one is gone: nothing to send", 1, sent.size)
        assertEquals(listOf("a", "d"), names)
    }

    @Test fun twoMovesGoOneAfterTheOtherAndNoOldListComesBetween() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("a", 1f)
        assertEquals("one at a time", listOf(told("a", "b")), sent.map { it.told() })
        assertEquals(listOf("b", "c", "a"), names)
        comes(plain("b", "a", "c"))
        assertEquals("the first move's list would jump back", listOf("b", "c", "a"), names)
        answer()
        assertEquals(listOf(told("a", "b"), told("a", "c")), sent.map { it.told() })
        comes(plain("b", "c", "a", "new"))
        assertEquals(listOf("b", "c", "a"), names)
        answer()
        assertEquals("the last list is there once nothing is on its way", listOf("b", "c", "a", "new"), names)
        comes(plain("c", "b"))
        assertEquals("and the next at once", listOf("c", "b"), names)
    }

    /** An integration may tell of no change after the last move: the list in hand is then the one from before it. */
    @Test fun aListFromBeforeTheLastMoveIsReadAgainAndNotShown() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("a", 1f)
        answer()
        comes(list(listOf(item("b"), item("a"), item("new"), item("c", more = """, "due": "2026-11-20""""))))
        val open = lists.size
        answer()
        assertEquals("as it was let go, with what's new in it", listOf("b", "c", "new", "a"), names)
        assertEquals("c is due now", 1, all(card).count { it.isShown && it is DueRow })
        assertEquals("and asked for", open + 1, lists.size)
        // Only the read's answer: the card's own subscription hears nothing.
        lists.last()(plain("c", "b", "a"))
        idle()
        assertEquals("what's there is shown", listOf("c", "b", "a"), names)
        assertEquals("the read is over", open, lists.size)
    }

    /** What waits for its turn was meant for the list of the connection it was made on. */
    @Test fun aMoveThatWaitsIsDroppedWithItsConnection() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("c", -9f)
        val open = lists.size
        connection = 2
        answer()
        assertEquals("only the first was sent", listOf(told("a", "b")), sent.map { it.told() })
        assertEquals("and the list is read", open + 1, lists.size)
        comes(plain("b", "a", "c"))
        assertEquals(listOf("b", "a", "c"), names)
        move("c", -9f)
        assertEquals("the next goes out on the new one", told("c", null), sent.last().told())
    }

    /** Nobody knows what the list is on the connection that comes. */
    @Test fun aMoveMadeWithoutAConnectionIsNotSentLater() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        connection = null
        move("c", -9f)
        connection = 2
        val open = lists.size
        answer()
        assertEquals(1 to open + 1, sent.size to lists.size)
    }

    @Test fun movesThatWaitGoOutThoughTheModeEnds() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("c", -9f)
        menu("Exit reorder mode")
        answer()
        assertEquals(listOf(told("a", "b"), told("c", null)), sent.map { it.told() })
    }

    /** Two fingers on one handle: the row follows the one that came first, and is let go with it. */
    @Test fun aSecondFingerOnTheHandleChangesNothing() {
        show(plain("a", "b", "c", "d"))
        menu()
        val h = handle("a")
        val row = h.parent as View
        val ids = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } }
        fun send(action: Int, vararg ys: Pair<Int, Float>) {
            val at = Array(ys.size) { i -> MotionEvent.PointerCoords().apply { x = 10f; y = ys[i].second } }
            val who = Array(ys.size) { i -> ids[ys[i].first] }
            MotionEvent.obtain(0, 0, action, ys.size, who, at, 0, 0, 1f, 1f, 0, 0, 0, 0).let { h.onTouchEvent(it); it.recycle() }
            idle(16)
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 0 to 10f)
        send(MotionEvent.ACTION_MOVE, 0 to 10f + h.height)
        val down = row.translationY
        assertTrue("$down", down > h.height / 2f)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 0 to 10f + h.height, 1 to 30f)
        send(MotionEvent.ACTION_MOVE, 0 to 10f + h.height, 1 to 45f)
        assertEquals("the second moves nothing", down, row.translationY, 0.01f)
        send(MotionEvent.ACTION_POINTER_UP or second, 0 to 10f + h.height, 1 to 45f)
        assertEquals("nor by going", down to 0, row.translationY to sent.size)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 0 to 10f + h.height, 1 to 30f)
        send(MotionEvent.ACTION_POINTER_UP, 0 to 10f + h.height, 1 to 30f)
        assertEquals("let go with the first", listOf(told("a", "b")), sent.map { it.told() })
        send(MotionEvent.ACTION_MOVE, 1 to 150f)
        send(MotionEvent.ACTION_UP, 1 to 150f)
        assertEquals("the one that's left drags nothing", 1, sent.size)
        assertTrue(handles.all { (it.parent as View).translationY == 0f })
    }

    @Test fun aRefusedMoveIsUndoneAndTold() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("c", -9f)
        assertEquals(listOf("c", "b", "a"), names)
        answer(ok = false, message = "No such item")
        assertEquals("the one after it too", listOf("a", "b", "c"), names)
        assertEquals(1, sent.size)
        assertTrue(toasts.single().message, toasts.single().message.endsWith("No such item"))
    }

    /** The connection goes while a move is on its way: every request that waits is answered so (HaWsTransport). */
    @Test fun aLostConnectionDoesntFreezeTheList() {
        show(plain("a", "b", "c"))
        menu()
        move("a", 1f)
        move("b", 9f)
        comes(plain("a", "b", "c"))
        answer(ok = false, message = "Connection to Home Assistant lost")
        assertEquals("as before both moves", listOf("a", "b", "c"), names)
        // Back again: the subscription starts anew with the whole list. Home Assistant may have made the first move.
        comes(plain("b", "a", "c"))
        assertEquals(listOf("b", "a", "c"), names)
        move("c", -9f)
        assertEquals("and the next move goes out", told("c", null), sent.last().told())
        assertEquals(2, sent.size)
    }

    @Test fun aMovedItemComesRightAfterTheOneAboveItInTheWholeList() {
        // The done one between them isn't shown: as Home Assistant's card, b's new place counts from a.
        show(list(listOf(item("a"), item("done", "completed"), item("b"), item("c"))), """{"hide_completed": true}""")
        menu()
        move("c", -1f)
        assertEquals(told("c", "a"), sent.single().told())
        answer()
        menu("Exit reorder mode")
        assertEquals(listOf("a", "c", "b"), names)
    }

    @Test fun theModeEndsWithWhatItNeeds() {
        show(plain("a", "b"))
        menu()
        val h = press("a")
        drag(h, 60f)
        state("unavailable")
        idle()
        assertTrue("a drag is off with the list", handles.all { (it.parent as View).translationY == 0f && !it.isEnabled })
        drop(h)
        assertEquals(0, sent.size)
        state()
        idle()
        assertEquals("and the mode is still there", 2, handles.size)
        state(features = 7)
        idle()
        assertEquals("a list that moves nothing any more", 0, handles.size)
        state()
        idle()
        menu("Reorder items")
        comes(list(listOf(item("a", "completed"))))
        comes(plain("a", "b"))
        assertEquals("nothing was left to move", 0, handles.size)
        menu("Reorder items")
        (page.parent as ViewGroup).removeView(page)
        activity.setContentView(FrameLayout(activity).apply { addView(page, FrameLayout.LayoutParams(400, 700)) })
        idle()
        comes(plain("a", "b"))
        assertEquals("the card was away", 0, handles.size)
    }

    /** The photos over the dashboard, the black, the screen off, another view: whoever comes next finds a list, not handles. */
    @Test fun theModeEndsOnceNobodyLooksAtIt() {
        state()
        val vv = VitroView(activity, store, 0)
        vv.useTestSession(testSession(store = store, accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) },
            subscribeWs = { _, onEvent, _ -> lists += onEvent; { lists -= onEvent } }))
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(400, 700)) })
        val todo = """{"cards": [{"type": "todo-list", "entity": "todo.chores"}]}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$todo, {"cards": []}]}""")), null)
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        idle(500)
        fun reordering(): Boolean {
            comes(plain("a", "b"))
            card = all(vv).filterIsInstance<TodoListCardView>().first()
            return handles.isNotEmpty()
        }
        for ((what, away, back) in listOf<Triple<String, () -> Unit, () -> Unit>>(
            Triple("the photos", { vv.cover.set(true) }, { vv.cover.set(false) }),
            Triple("the black", { vv.cover.setDark(true) }, { vv.cover.setDark(false) }),
            Triple("the screen off", { vv.activityShown = false }, { vv.activityShown = true }),
            Triple("another view", { vv.renderView(1, forceRebuild = false) }, { vv.renderView(0, forceRebuild = false) }),
        )) {
            assertFalse(what, reordering())
            menu("Reorder items")
            assertTrue(what, reordering())
            away()
            idle(500)
            back()
            idle(500)
            assertFalse(what, reordering())
        }
    }

    @Test fun nearAnEdgeThePageScrollsAsFarAsTheListGoes() {
        show(list((1..30).map { item("$it") }), height = 400)
        menu()
        val h = press("2")
        val bottom = IntArray(2).also(page::getLocationOnScreen)[1] + page.height
        drag(h, bottom - 4f - finger)
        repeat(80) { idle(50) } // a frame each
        assertEquals("to the list's end", page.getChildAt(0).height - page.height, page.scrollY)
        drop(h)
        assertEquals(told("2", "30"), sent.single().told())
    }

    @Test fun withoutAFingerItMovesByOnePlace() {
        show(plain("a", "b", "c"))
        menu()
        val b = handle("b")
        assertEquals("Drag and drop, Item b", b.contentDescription)
        val actions = b.createAccessibilityNodeInfo().actionList.associate { it.id to it.label }
        assertEquals("Move up" to "Move down", actions[android.R.id.accessibilityActionScrollUp] to actions[android.R.id.accessibilityActionScrollDown])
        assertTrue(b.performAccessibilityAction(android.R.id.accessibilityActionScrollUp, null))
        assertEquals(listOf("b", "a", "c"), names)
        assertFalse("it's the first now", handle("b").performAccessibilityAction(android.R.id.accessibilityActionScrollUp, null))
        answer()
        val alt = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0, KeyEvent.META_ALT_ON)
        assertTrue(handle("b").onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, alt))
        assertEquals(listOf(told("b", null), told("b", "a")), sent.map { it.told() })
    }

    @Test fun aListThatCantMoveItemsHasNoMenu() {
        show(plain("a", "b"), features = 7)
        assertTrue(all(card).none { it.isShown && it.contentDescription == "Active menu" })
        show(plain("a", "b"), """{"display_order": "alpha_asc"}""")
        assertTrue(all(card).none { it.isShown && it.contentDescription == "Active menu" })
    }
}
