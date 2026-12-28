/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.DateTimeFields
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.updateCardsHidden
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The dashboard's windows (#3981) with a view of it beside the page: over the photos (#3923) none opens or stays from either,
 * and in a notification (#4134) people use the view, so it has windows of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp-port-mdpi")
class WindowsBesideThePageTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private lateinit var controller: ActivityController<Activity>
    private lateinit var activity: Activity
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var root: FrameLayout
    private val host = RecordingHost()
    private val frontend = RecordingEngine()

    /** Each opens a window of its own on a dashboard. */
    private val cards = """
        {"type": "tile", "entity": "light.desk", "tap_action": {"action": "toggle", "confirmation": {"text": "Sure?"}}},
        {"type": "entities", "entities": ["input_select.mode", "input_datetime.day", "lock.door", {"entity": "light.desk", "secondary_info": "last-changed"}]},
        {"type": "todo-list", "entity": "todo.home"},
        {"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "sub_button": [{"entity": "input_select.mode", "show_state": true}]}"""
    private fun view(path: String, more: String = "") = JSONObject("""{"views": [{"title": "$path", "path": "$path", "cards": [$cards$more]}]}""")

    @Before
    fun setUp() {
        HaConfirmDialog.forget()
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        activity = controller.get()
        server.dashboardConfigs = mapOf("idle" to view("idle"), "wall-test" to view("living"), "web" to JSONObject("""{"strategy": {"type": "areas"}}"""))
        server.dashboards = JSONArray("""[{"url_path": "wall-test", "title": "Wall", "require_admin": false}, {"url_path": "idle", "title": "Idle", "require_admin": false}, {"url_path": "web", "title": "Web", "require_admin": false}]""")
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.initialEntities.put("light.desk", JSONObject("""{"s": "off", "a": {"friendly_name": "Desk", "supported_color_modes": ["onoff"]}}"""))
        server.initialEntities.put("input_select.mode", JSONObject("""{"s": "day", "a": {"friendly_name": "Mode", "options": ["day", "night"]}}"""))
        server.initialEntities.put("input_datetime.day", JSONObject("""{"s": "2026-12-24", "a": {"friendly_name": "Day", "has_date": true, "has_time": false}}"""))
        server.initialEntities.put("lock.door", JSONObject("""{"s": "locked", "a": {"friendly_name": "Door", "code_format": "^\\d{4}${'$'}"}}"""))
        server.initialEntities.put("lock.gate", JSONObject("""{"s": "locked", "a": {"friendly_name": "Gate", "code_format": "^\\d{4}${'$'}"}}"""))
        server.initialEntities.put("todo.home", JSONObject("""{"s": "1", "a": {"friendly_name": "Home", "supported_features": 127}}"""))
        server.todoItems.put(JSONObject().put("uid", "a").put("summary", "Milk").put("status", "needs_action"))
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
        engine = VitroEngine(
            fallback = frontend, settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        root = FrameLayout(activity).apply { addView(page.view) }
        activity.setContentView(root)
        showWindow(activity.window.decorView)
        page.load("${FakeHaServer.BASE}/wall-test/living")
        wait("ready") { host.messages("ready").isNotEmpty() }
        later(1_000)
        items(dashboard)
    }

    @After
    fun tearDown() {
        HaConfirmDialog.forget()
        page.close()
        engine.islandServer.stop()
        server.shutdown()
    }

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun wait(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { later(100) }, cond = cond)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private val dashboard get() = (page.view as ViewGroup).getChildAt(0) as VitroView
    private fun items(on: View) {
        wait("to-do items") { all(on).filterIsInstance<TodoItemRow>().isNotEmpty() }
    }
    /** The services called up to now. The fake server hears of them on a thread of its own, so a marker goes after them first, on the same socket. */
    private fun sent(): List<String> {
        val markers = server.commands(MARKER).size
        dashboard.session!!.callWs(JSONObject().put("type", MARKER)) { _, _, _ -> }
        wait("what was sent") { server.commands(MARKER).size > markers }
        return server.commands("call_service").map { it.getString("domain") + "." + it.getString("service") }
    }

    /** The view as Core keeps it over the photos, on top of the page; with [use] as a notification does. */
    private inner class Over(use: ViewBlock.Use? = null) {
        var shown: View? = null
        var times = 0
        val handle = page.openBlock(ViewBlock("idle", "idle", 360, true, use = use)) { v, _ ->
            shown?.let(root::removeView)
            shown = v
            times++
            v?.let { root.addView(it, FrameLayout.LayoutParams(420, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }!!

        fun close() { handle.close(); shown?.let(root::removeView); later(700) }

        init { wait("the view") { shown != null }; later(500); items(shown!!) }

        fun edit(more: String) {
            val before = times
            server.dashboardConfigs += "idle" to view("idle", more)
            val s = server.sockets.last()
            for (m in s.received) if (m.optString("type") == "subscribe_events" && m.optString("event_type") == "lovelace_updated") {
                server.pushEvent(m.getInt("id"), JSONObject().put("event_type", "lovelace_updated").put("data", JSONObject().put("url_path", "idle")))
            }
            wait("the edit") { times > before }
            later(500)
        }
    }

    private fun dialogs() = ShadowDialog.getShownDialogs().filter { !shadowOf(it).hasBeenDismissed() }
    private fun popup() = shadowOf(activity.application as Application).latestPopupWindow?.takeIf { it.isShowing }

    private fun close() {
        dialogs().forEach { it.dismiss() }
        popup()?.dismiss()
        dashboard.closeMoreInfo()
        HaConfirmDialog.forget()
        later(700)
    }

    /** Opens each of the windows [v]'s cards have, as a click that's no touch would, and says which came. */
    private fun opened(v: View): Set<String> {
        val found = sortedSetOf<String>()
        fun attempt(kind: String, open: () -> Unit) {
            open()
            Thread.sleep(5) // the fake Home Assistant answers on a thread of its own
            later(700)
            if (dialogs().isNotEmpty() || popup() != null) found += kind
            close()
        }
        items(v)
        attempt("confirmation") { all(v).filterIsInstance<TileCardView>().first().performClick() }
        attempt("dropdown") { all(v).first { it.javaClass.simpleName == "SelectField" }.performClick() }
        attempt("Bubble menu") { all(v).filterIsInstance<BubbleSubButtonView>().single().performClick() }
        all(v).filterIsInstance<DateTimeFields>().single().let { f -> attempt("date") { f.open(java.time.LocalDate.of(2026, 12, 24)) {} }; f.dialog?.close() }
        all(v).filterIsInstance<TodoListCardView>().single().let { c -> attempt("to-do") { all(c).filterIsInstance<TodoItemRow>().first().performClick() }; c.editDialog?.close() }
        later(700)
        return found
    }

    /** Everything else on it too, by click and as TalkBack does it. */
    private fun pressAll(v: View) {
        for (c in all(v)) if (c.isClickable || c.hasOnClickListeners()) {
            c.performClick(); later(300)
            c.performLongClick(); later(300)
            c.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null); later(300)
            assertEquals("a window from ${c.javaClass.simpleName}", 0, dialogs().size + (if (popup() != null) 1 else 0))
            assertTrue("the page as it was, after ${c.javaClass.simpleName}", dashboard.openSheet == null && dashboard.dashboardShown)
        }
        assertEquals(emptyList<String>(), sent())
    }

    @Test
    fun nothingOpensFromEitherViewWhileThePhotosShowAndAllDoesAfter() {
        val normally = opened(dashboard)
        assertEquals("on a dashboard", setOf("confirmation", "dropdown", "Bubble menu", "date", "to-do"), normally)
        later(1_000)
        page.setCovered(true)
        val over = Over()
        assertEquals("from the view over the photos", emptySet<String>(), opened(over.shown!!))
        pressAll(over.shown!!)
        assertEquals("from the dashboard under them", emptySet<String>(), opened(dashboard))
        over.edit(""", {"type": "entities", "entities": ["input_select.mode"]}""")
        items(over.shown!!)
        assertEquals("from its new version", emptySet<String>(), opened(over.shown!!))
        // The panel sleeps under black over the photos and wakes to them.
        page.setDark(true)
        assertEquals("in the dark", emptySet<String>(), opened(over.shown!!) + opened(dashboard))
        page.setDark(false)
        assertEquals("awake, the photos still there", emptySet<String>(), opened(over.shown!!) + opened(dashboard))
        val old = over.shown!!
        over.handle.close(); root.removeView(old); page.setCovered(false); later(500)
        assertFalse("nothing left of it to press", old.isAttachedToWindow)
        assertEquals("the dashboard as before", normally, opened(dashboard))
    }

    @Test
    fun whatWasOpenClosesAndAnUnsavedToDoWaitsForThePhotosToGo() {
        all(dashboard).filterIsInstance<TodoItemRow>().first().performClick(); later(700)
        val card = all(dashboard).filterIsInstance<TodoListCardView>().single()
        val editor = card.editDialog!!
        val dialog = ShadowDialog.getLatestDialog()
        editor.view!!.summaryField.editor.setText("Bread"); later(100)
        page.setCovered(true)
        val hidden = { assertTrue("still open", !shadowOf(dialog).hasBeenDismissed()); assertEquals("out of sight", View.GONE, dialog.window!!.decorView.visibility) }
        hidden()
        val over = Over()
        hidden()
        // Its own views, new versions and states do nothing to the page's windows.
        all(root).filterIsInstance<VitroView>().filter { it !== dashboard }.also { assertEquals(1, it.size) }.forEach { it.updateCardsHidden() }
        hidden()
        over.edit(""", {"type": "entities", "entities": ["input_select.mode"]}""")
        all(root).filterIsInstance<VitroView>().filter { it !== dashboard }.forEach { it.updateCardsHidden() }
        hidden()
        page.setDark(true); hidden()
        page.setDark(false); hidden()
        over.handle.close(); root.removeView(over.shown); hidden()
        page.setCovered(false); later(300)
        assertEquals("back", View.VISIBLE, dialog.window!!.decorView.visibility)
        assertEquals("Bread", editor.view!!.summaryField.editor.text.toString())
        assertFalse(sent().any { it.startsWith("todo") })
        editor.view!!.saveButton.performClick()
        wait("saved") { sent().contains("todo.update_item") }
    }

    @Test
    fun anOldConfirmationIsGoneAndSendsNothing() {
        all(dashboard).filterIsInstance<TileCardView>().first().performClick(); later(700)
        val ok = HaConfirmDialog.lastView!!.confirmButton
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        page.setCovered(true)
        val over = Over()
        assertEquals(0, dialogs().size)
        ok.performClick(); later(700)
        over.handle.close(); root.removeView(over.shown); page.setCovered(false); later(700)
        assertEquals("nor does it come back", 0, dialogs().size)
        assertEquals(emptyList<String>(), sent())
    }

    @Test
    fun aLateTodoAnswerStillLeavesTheRowShown() {
        val prev = server.answerDelayMs
        server.answerDelayMs = { if (it == "todo/item/subscribe") 150L else prev(it) }
        val over = Over()
        try {
            Thread.sleep(200)
            later(300)
            assertTrue("a late server answer doesn't empty the card", all(over.shown!!).filterIsInstance<TodoItemRow>().isNotEmpty())
        } finally {
            server.answerDelayMs = prev
            over.close()
        }
    }

    private fun notification() = Over(ViewBlock.Use(onSheet = {}) {})

    /** Unlock in the lock's row on [v], up to its code's dialog. */
    private fun askCode(v: View) = all(v).filterIsInstance<TextView>().last { it.text == "Unlock" }.performClick()
    private fun code(): EnterCodeView { wait("the code's dialog") { dialogs().isNotEmpty() }; return HaCodeDialog.lastView!! }
    private fun EnterCodeView.enter() { codeInput.setText("1234"); later(100); submitButton!!.performClick(); later(700) }

    @Test
    fun aNotificationsViewOpensAllTheDashboardDoes() {
        val normally = opened(dashboard)
        later(1_000)
        val over = notification()
        assertEquals("from the notification", normally, opened(over.shown!!))
        assertEquals("from the dashboard beside it", normally, opened(dashboard))
        over.edit(""", {"type": "entities", "entities": ["input_select.mode"]}""")
        assertEquals("from its new version", normally, opened(over.shown!!))
        over.close()
    }

    /** Gone with the notification, drawn anew, or the panel asleep: what was open is cancelled, and an OK pressed after sends nothing. */
    @Test
    fun aNotificationsQuestionGoesWithItAndSendsNothing() {
        var edits = 0
        val goes = mapOf<String, (Over) -> Unit>(
            "closed" to { it.close() }, "drawn anew" to { it.edit(""", {"type": "entities", "title": "Edit ${edits++}", "entities": ["light.desk"]}""") },
            "photos" to { page.setCovered(true) }, "asleep under black" to { page.setDark(true) },
        )
        for ((how, go) in goes) {
            val code = notification()
            askCode(code.shown!!)
            val lock = code()
            go(code)
            assertEquals("$how: the code", 0, dialogs().size)
            runCatching { lock.enter() }
            code.close(); page.setCovered(false); page.setDark(false)
            HaConfirmDialog.forget()
            val sure = notification()
            all(sure.shown!!).filterIsInstance<TileCardView>().first().performClick(); later(700)
            assertEquals("$how: asked", 1, dialogs().size)
            val ok = HaConfirmDialog.lastView!!.confirmButton
            go(sure)
            assertEquals("$how: the question", 0, dialogs().size)
            runCatching { ok.performClick() }; later(700)
            sure.close(); page.setCovered(false); page.setDark(false); later(700)
            assertEquals("$how: not back", 0, dialogs().size)
            assertEquals(how, emptyList<String>(), sent())
            HaConfirmDialog.forget()
        }
    }

    /** Whether the lock has a code of its own is asked first, and the notification may be gone by the answer. */
    @Test
    fun aCodeStillLookedUpAsTheNotificationClosesNeverOpens() {
        val over = notification()
        server.holdTypes += "config/entity_registry/get"
        askCode(over.shown!!); later(300)
        over.close()
        server.release("config/entity_registry/get")
        later(2_000)
        assertEquals(0, dialogs().size)
        assertEquals(emptyList<String>(), sent())
    }

    /** The dashboard is out of sight, and nothing opens from it. The notification is over Home Assistant's page, and its lock is the one that opens. */
    @Test
    fun overHomeAssistantsOwnPageANotificationsCodeActsOnItsOwnLock() {
        server.dashboardConfigs += "idle" to JSONObject(view("idle").toString().replace("lock.door", "lock.gate"))
        page.load("${FakeHaServer.BASE}/web")
        wait("handed over") { frontend.pages.any { p -> p.loads.any { "/web" in it } } }
        later(2_000)
        assertFalse(dashboard.dashboardShown)
        val over = notification()
        askCode(dashboard); later(1_000)
        assertEquals("from the dashboard behind it", 0, dialogs().size)
        askCode(over.shown!!)
        code().enter()
        assertEquals(listOf("lock.unlock"), sent())
        val call = server.commands("call_service").single().toString()
        assertTrue(call, "lock.gate" in call && "1234" in call && "lock.door" !in call)
        over.close()
    }

    /** Someone typed on the dashboard: a notification that comes and goes leaves that alone. */
    @Test
    fun aNotificationLeavesTheDashboardsWindowsAlone() {
        all(dashboard).filterIsInstance<TodoItemRow>().first().performClick(); later(700)
        val editor = all(dashboard).filterIsInstance<TodoListCardView>().single().editDialog!!
        editor.view!!.summaryField.editor.setText("Bread")
        val over = notification()
        over.edit(""", {"type": "entities", "entities": ["light.desk"]}""")
        over.close()
        assertEquals(1, dialogs().size)
        assertEquals("Bread", editor.view!!.summaryField.editor.text.toString())
    }

    /**
     * The screen goes off and on as Android does it (`ActivityThread`): the activity's window is hidden once the activity stopped,
     * and still hidden as everyone hears of the start.
     */
    private fun offAndOn(asleep: () -> Unit = {}) {
        val window = activity.window.decorView
        controller.pause().stop()
        window.visibility = View.INVISIBLE
        later(1_000)
        asleep()
        controller.restart() // and its start
        assertEquals("hidden as it starts", View.INVISIBLE, window.visibility)
        window.visibility = View.VISIBLE
        controller.resume()
        later(1_000)
    }

    @Test
    fun whatSomeoneTypedInANotificationIsThereAfterTheScreenWasOff() {
        val over = notification()
        all(over.shown!!).filterIsInstance<TodoItemRow>().first().performClick(); later(700)
        val editor = all(over.shown!!).filterIsInstance<TodoListCardView>().single().editDialog!!
        editor.view!!.summaryField.editor.setText("Bread")
        // Something on the page changes meanwhile, which looks at its windows too.
        offAndOn { dashboard.updateCardsHidden() }
        assertEquals("still open", 1, dialogs().size)
        assertEquals("Bread", editor.view!!.summaryField.editor.text.toString())
        editor.view!!.saveButton.performClick()
        wait("saved") { sent().contains("todo.update_item") }
        over.close()
    }

    /** The energy's date picker, say, has its place at a card's button. A question of the page and one of the notification close all the same. */
    @Test
    fun aDialogAtItsButtonStaysAndAQuestionClosesAsTheScreenGoesOff() {
        val button = all(dashboard).filterIsInstance<TileCardView>().first()
        val picker = Dialog(activity).apply { setContentView(View(activity)); show() }
        OpenWindows.add(OpenWindows.Window(activity, button, input = true, dialog = picker) {})
        offAndOn { dashboard.updateCardsHidden() }
        assertEquals("the picker", listOf<Dialog>(picker), dialogs())
        picker.dismiss()
        val over = notification()
        for (v in listOf(dashboard, over.shown!!)) {
            all(v).filterIsInstance<TileCardView>().first().performClick(); later(700)
            assertEquals(1, dialogs().size)
            offAndOn()
            assertEquals("the question, " + (if (v === dashboard) "the page's" else "the notification's"), emptyList<Dialog>(), dialogs())
            HaConfirmDialog.forget()
        }
        over.close()
        assertEquals(emptyList<String>(), sent())
    }

    /** Whoever holds a window that's gone holds its activity. */
    @Test
    fun nothingIsLeftOfAPageThatGoes() {
        val over = notification()
        askCode(over.shown!!); code()
        over.close()
        // Other tests' windows are in there too, each with its own activity.
        fun held() = org.robolectric.util.ReflectionHelpers.getField<List<OpenWindows.Window>>(OpenWindows, "open").count { OpenWindows.activityOf(it.context) === activity }
        assertEquals("the notification's", 0, held())
        // One that stays while the screen is off, up to the end of its activity.
        all(dashboard).filterIsInstance<TodoItemRow>().first().performClick(); later(700)
        assertEquals(1, held())
        controller.pause().stop()
        assertEquals("off", 1, held())
        controller.destroy()
        assertEquals("the page's", 0, held())
    }

    private companion object { const val MARKER = "test/marker" }
}
