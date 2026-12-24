/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.DateTimeFields
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.HaToken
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The dashboard's windows (#3981) while one of its views shows over the photos (#3923): none opens or stays from either. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp-port-mdpi")
class WindowsOverPhotosTest {
    private val server = FakeHaServer()
    private lateinit var activity: Activity
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var root: FrameLayout
    private val host = RecordingHost()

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
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboardConfigs = mapOf("idle" to view("idle"), "wall-test" to view("living"))
        server.dashboards = JSONArray("""[{"url_path": "wall-test", "title": "Wall", "require_admin": false}, {"url_path": "idle", "title": "Idle", "require_admin": false}]""")
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.initialEntities.put("light.desk", JSONObject("""{"s": "off", "a": {"friendly_name": "Desk", "supported_color_modes": ["onoff"]}}"""))
        server.initialEntities.put("input_select.mode", JSONObject("""{"s": "day", "a": {"friendly_name": "Mode", "options": ["day", "night"]}}"""))
        server.initialEntities.put("input_datetime.day", JSONObject("""{"s": "2026-12-24", "a": {"friendly_name": "Day", "has_date": true, "has_time": false}}"""))
        server.initialEntities.put("lock.door", JSONObject("""{"s": "locked", "a": {"friendly_name": "Door", "code_format": "^\\d{4}${'$'}"}}"""))
        server.initialEntities.put("todo.home", JSONObject("""{"s": "1", "a": {"friendly_name": "Home", "supported_features": 127}}"""))
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
        engine = VitroEngine(
            fallback = RecordingEngine(), settings = { settings }, enabled = { true },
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
    private fun items(on: View) { all(on).filterIsInstance<TodoListCardView>().single().setItemsForTest(listOf(TodoItem("a", "Milk", false))); later(300) }
    private fun sent() = server.commands("call_service").map { it.getString("domain") + "." + it.getString("service") }

    /** The view over the photos as Core keeps it, on top of the page. */
    private inner class Over {
        var shown: View? = null
        var times = 0
        val handle = page.openBlock(ViewBlock("idle", "idle", 360, true)) { v, _ ->
            shown?.let(root::removeView)
            shown = v
            times++
            v?.let { root.addView(it, FrameLayout.LayoutParams(420, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }!!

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
}
