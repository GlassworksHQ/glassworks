/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoMenu
import dev.glassworks.engine.vitro.cards.MoreInfoRows
import dev.glassworks.engine.vitro.cards.ChartTip
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.DatePickerDialog
import dev.glassworks.engine.vitro.cards.DateRangePicker
import dev.glassworks.engine.vitro.cards.DateTimeFields
import dev.glassworks.engine.vitro.cards.EnergyTip
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.PickerPlacement
import dev.glassworks.engine.vitro.cards.StateTimesTip
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.showLightColorInput
import dev.glassworks.engine.vitro.cards.UpdateBackupDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.DateRangeSelection
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroView
import java.time.LocalDate
import java.util.concurrent.TimeUnit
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/**
 * What each window of its own does as its dashboard goes out of sight (#3981). Closed counts as cancelled: what's left of
 * it sends nothing, and it doesn't come back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class HiddenWindowsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()
    private val connection = ArrayList<(Boolean) -> Unit>()
    private val store = EntityStore()
    private lateinit var vv: VitroView
    private val session by lazy {
        testSession(store, callService = { d, s, _, _ -> did += "$d.$s" }, callWs = ::ws,
            watchConnection = { f -> connection += f; { connection -= f } })
    }
    /** Only what acts is noted: a to-do is saved this way. */
    private fun ws(m: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        if (m.optString("type") == "call_service") did += m.getString("service")
        done(true, JSONObject(), null)
    }
    private val ctx by lazy { testContext(activity, store, session = session) }

    private enum class Fate { CLOSED, HIDDEN, STAYS }

    /** [showing]: it's there, hidden or not. [press]: the button that sends. */
    private class Open(val dialog: Dialog?, val showing: () -> Boolean, val button: View? = null, val press: () -> Unit = {}) {
        /** Android says a hidden dialog isn't showing. */
        constructor(dialog: Dialog, button: View) : this(dialog, { !shadowOf(dialog).hasBeenDismissed() }, button, { button.performClick() })
    }

    /** A touch at [at] on the screen, on the window on top there, as Android sends it: a hidden one gets none. */
    private fun touch(at: Pair<Float, Float>) {
        val top = ShadowDialog.getShownDialogs().lastOrNull { !shadowOf(it).hasBeenDismissed() && it.window!!.decorView.visibility == View.VISIBLE }?.window?.decorView ?: return
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, a, at.first, at.second, 0).let { top.dispatchTouchEvent(it); it.recycle() }
        idle(300)
    }

    private val ways = mapOf<String, (Boolean) -> Unit>(
        "another view" to { away -> vv.navigateToView(if (away) "two" else "one") },
        "HA's page" to { away -> vv.visibility = if (away) View.GONE else View.VISIBLE; vv.dashboardShown = !away },
        "photos" to { away -> vv.cover.set(away) },
        "sleep by black" to { away -> vv.cover.setDark(away) },
        "screen off" to { away -> vv.activityShown = !away },
    )
    private val closes = ways.keys.associateWith { Fate.CLOSED }
    private val input = closes + mapOf("sleep by black" to Fate.HIDDEN, "screen off" to Fate.STAYS)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified V : View> one(): V = all(vv).filterIsInstance<V>().first()
    private fun idle(ms: Long = 0) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @Before fun dashboard() {
        HaConfirmDialog.forget()
        HaCodeDialog.lastShown = null
        EnergyTip.close()
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        store.putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp"), lastChanged = 1.7e9))
        store.putLocal(EntityState("input_datetime.day", "2026-12-24", mapOf("friendly_name" to "Day", "has_date" to true, "has_time" to false)))
        store.putLocal(EntityState("todo.home", "1", mapOf("supported_features" to 127)))
        vv = VitroView(activity, store, 0xFF000000.toInt()).also(OpenWindows::page)
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { d, s, _, _ -> did += "$d.$s" }, callWs = ::ws)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": [
            {"type":"custom:bubble-card","card_type":"button","entity":"light.lamp",
             "sub_button":[{"entity":"light.lamp","sub_button_type":"slider"}]},
            {"type": "tile", "entity": "light.lamp", "tap_action": {"action": "toggle", "confirmation": {"text": "Sure?"}}},
            {"type": "entities", "entities": ["input_datetime.day"]}, {"type": "todo-list", "entity": "todo.home"}]}, {"path": "two", "cards": []}]}""")), null)
        activity.setContentView(vv)
        showWindow(activity.window.decorView)
        idle()
    }

    @After fun forget() = HaConfirmDialog.forget()

    private fun confirmation(): Open {
        one<TileCardView>().performClick(); idle(500)
        val d = HaConfirmDialog.lastShown!!; val v = HaConfirmDialog.lastView!!
        return Open(d, v.confirmButton)
    }

    private fun code(): Open {
        HaCodeDialog.ask(ctx, "text", "Disarm", onCancel = { did += "cancel" }) { did += "code" }; idle(300)
        val d = HaCodeDialog.lastShown!!; val v = HaCodeDialog.lastView!!
        v.codeInput.setText("1234")
        return Open(d, all(v).filterIsInstance<HaButton>().last())
    }

    private fun backup(): Open {
        UpdateBackupDialog.ask(ctx) { if (it != UpdateBackupDialog.Answer.NONE) did += "$it" }; idle(300)
        return Open(UpdateBackupDialog.lastShown!!, UpdateBackupDialog.lastView!!.create)
    }

    private fun date(): Open {
        val f = one<DateTimeFields>()
        f.open(LocalDate.of(2026, 12, 24)) { did += "date $it" }; idle(300)
        val v = f.dialog!!.view!!
        val d = ShadowDialog.getLatestDialog()
        return Open(d, v.buttons["ui.common.ok"]!!)
    }

    private fun todo(text: String?): Open {
        val card = one<TodoListCardView>()
        card.setItemsForTest(listOf(TodoItem("a", "Milk", false))); idle()
        all(card).filterIsInstance<TodoItemRow>().first().performClick(); idle(300)
        val e = card.editDialog!!; val v = e.view!!
        if (text != null) v.summaryField.editor.setText(text)
        idle(); did.clear()
        val d = ShadowDialog.getLatestDialog()
        return Open(d, v.saveButton)
    }

    private fun color(): Open {
        val d = showLightColorInput(ctx, 0xffff0000.toInt()) { did += "color" }; idle()
        return Open(d, d.getButton(AlertDialog.BUTTON_POSITIVE))
    }

    private fun popup(): Open = shadowOf(activity.application).latestPopupWindow.let { w -> Open(null, { w.isShowing }) }

    /** Opens it afresh for each way, and leaves nothing of it behind for the next. */
    private fun check(kind: String, fates: Map<String, Fate>, open: () -> Open) {
        for ((how, away) in ways) {
            val what = "$kind, $how"
            did.clear()
            val w = open()
            assertTrue("$what: opened", w.showing())
            away(true); idle(600)
            val decor = w.dialog?.window?.decorView
            when (fates.getValue(how)) {
                Fate.CLOSED -> {
                    assertFalse("$what: closed", w.showing())
                    did -= "cancel"
                    runCatching { w.press() }; idle(600)
                    assertEquals("$what: sends nothing", emptyList<String>(), did)
                }
                Fate.HIDDEN -> {
                    assertTrue("$what: kept", w.showing())
                    assertEquals("$what: out of sight and out of reach", View.GONE, decor!!.visibility)
                }
                Fate.STAYS -> assertTrue("$what: stays", w.showing() && decor!!.visibility == View.VISIBLE)
            }
            away(false); idle(600)
            assertEquals("$what: after", fates.getValue(how) != Fate.CLOSED, w.showing())
            if (w.showing()) assertEquals("$what: in sight again", View.VISIBLE, decor!!.visibility)
            w.dialog?.dismiss(); one<TodoListCardView>().editDialog?.close(); one<DateTimeFields>().dialog?.close(); idle(600)
            HaConfirmDialog.forget()
        }
    }

    @Test fun aConfirmationClosesEveryWay() = check("confirmation", closes, ::confirmation)
    @Test fun aBackupQuestionClosesEveryWay() = check("backup", closes, ::backup)
    @Test fun aCodeClosesEveryWayAndCountsAsCancelled() {
        check("code", closes, ::code)
        did.clear()
        code(); vv.cover.setDark(true)
        assertEquals("a lock's control goes back", listOf("cancel"), did)
        assertEquals("nothing typed is kept", "", HaCodeDialog.lastView?.codeInput?.text?.toString().orEmpty())
    }
    @Test fun aDateStaysOnlyThroughSleep() = check("date", input, ::date)
    @Test fun aColorStaysOnlyThroughSleep() = check("color", input, ::color)
    @Test fun aToDoStaysOnlyThroughSleep() = check("to-do", input) { todo(null) }

    /** Its text would be lost: it's out of sight under the photos, and there again after. */
    @Test fun aToDoWithUnsavedTextWaitsUnderThePhotosToo() {
        check("unsaved to-do", input + ("photos" to Fate.HIDDEN)) { todo("Bread") }
        val w = todo("Bread")
        vv.cover.set(true); vv.cover.set(false); idle(600)
        assertEquals("Bread", one<TodoListCardView>().editDialog!!.view!!.summaryField.text)
        w.press(); idle()
        assertTrue("and saves: $did", "update_item" in did)
    }

    /** Android turned dark meanwhile. The new cards would close a to-do's editor with its text, so they wait for that, and for nothing else out of sight. */
    @Test fun ofWhatsHiddenOnlyUnsavedTextHoldsATheme() {
        fun android(night: Boolean) {
            val c = Configuration(activity.resources.configuration)
            c.uiMode = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            @Suppress("DEPRECATION") activity.resources.updateConfiguration(c, null)
            vv.dispatchConfigurationChanged(c)
            idle(5_000)
        }
        val unsaved = todo("Bread"); val editor = one<TodoListCardView>().editDialog!!
        vv.cover.set(true); idle(600)
        android(true)
        assertFalse("its text is out of sight, not gone", vv.darkMode)
        vv.cover.set(false); idle(5_000)
        assertFalse("in sight again", vv.darkMode)
        assertEquals("Bread", editor.view!!.summaryField.text)
        unsaved.press(); idle(5_000)
        assertTrue("saved: $did", "update_item" in did)
        unsaved.dialog!!.dismiss(); idle(5_000)
        assertTrue("then the theme comes", vv.darkMode)

        todo(null)
        vv.cover.setDark(true); idle(600)
        android(false)
        assertFalse("a to-do nobody changed, hidden by the black", vv.darkMode)
        vv.cover.setDark(false); idle(600)

        confirmation()
        vv.cover.set(true); idle(600)
        android(true)
        assertTrue("a question the photos closed", vv.darkMode)
    }

    @Test fun aBubbleMainSliderClosesEveryWay() {
        check("Bubble slider", closes) {
            one<dev.glassworks.engine.vitro.cards.BubbleSubButtonView>().performClick()
            idle()
            popup()
        }
    }

    @Test fun tooltipsAndTheCameraMenuCloseEveryWay() {
        check("energy tip", closes) { EnergyTip.toggle(ctx, one<TileCardView>(), "Words"); idle(); popup() }
        check("More Info's menu", closes) {
            MoreInfoMenu(ctx).show(one<TileCardView>(), listOf(listOf(MoreInfoMenu.Item(MoreInfoRows.Row.SNAPSHOT, "download", "Download snapshot") {})))
            idle(); popup()
        }
        check("times tip", closes) {
            val time = TextView(activity).apply { text = "Now" }
            (one<TileCardView>().parent as ViewGroup).addView(time)
            StateTimesTip(ctx, time).bind(store["light.lamp"]); idle(); time.performClick(); idle(); popup()
        }
    }

    @Test fun aLogbookEntrysDetailClosesEveryWayAndOpensOverNothingElse() {
        val entry = LogbookEntry("light.lamp", "Lamp", null, "on", 1_795_543_680.0)
        fun detail() = LogbookDetailDialog(ctx, entry, HaLogbook.Users.NONE).also { it.show(); idle(600) }
        check("logbook detail", closes) { detail(); ShadowDialog.getLatestDialog().let { Open(it, it.window!!.decorView) } }
        vv.cover.set(true)
        assertFalse("under the photos", detail().isOpen)
    }

    /** New data draws a history chart in a new view, and its box goes with it (`ChartTaps`). */
    @Test fun aChartsBoxClosesEveryWayAlsoOnceItMovedToANewChart() {
        val tip = ChartTip(listOf(ChartTip.Part("Lamp", emptyList())))
        val row = one<TileCardView>().parent as ViewGroup
        fun chart() = ChartView(activity, 1f).also { row.addView(it, 200, 100); idle() }
        fun box(chart: ChartView, again: Boolean) = ChartTips.show(ctx, chart, tip, 20f, 20f, again = again).also { idle() }
        check("chart box", closes) { box(chart(), again = false); popup() }
        check("moved chart box", closes) {
            val old = chart().also { box(it, again = false) }
            ChartTips.keep()
            row.removeView(old)
            box(chart(), again = true)
            popup().also { OpenWindows.follow(vv); assertTrue("the chart it was on is gone, and it stays", it.showing()) }
        }
    }

    /** The panel sleeps by drawing black (the Mirror): the touch that wakes it lands on the black, never on what was open. */
    @Test fun theTouchThatWakesASleepByBlackReachesNoWindow() {
        for (open in listOf(::confirmation, ::code, ::date, ::color)) {
            did.clear()
            val w = open()
            // Where its OK is, on the screen.
            val ok = IntArray(2).also(w.button!!::getLocationOnScreen).let { it[0] + w.button.width / 2f to it[1] + w.button.height / 2f }
            vv.cover.setDark(true)
            touch(ok)
            did -= "cancel"
            assertEquals(emptyList<String>(), did)
            vv.cover.setDark(false); idle(600)
            w.dialog!!.dismiss(); one<DateTimeFields>().dialog?.close(); idle(600)
            HaConfirmDialog.forget()
        }
    }

    /** The cards are current before the black clears (#3986), with the waking finger still down: a window waits until it's up. */
    @Test fun aWindowStaysAwayUntilTheWakingFingerIsUpThoughTheCardsAreBack() {
        val w = date()
        val decor = w.dialog!!.window!!.decorView
        vv.cover.setDark(true); vv.cover.set(true); idle(600)
        vv.cover.set(false); idle(600)
        assertFalse("the cards go on", vv.cover.resting)
        assertFalse("the finger is still down", decor.visibility == View.VISIBLE)
        vv.cover.setDark(false); idle(600)
        assertTrue(w.showing())
        assertEquals("it's up", View.VISIBLE, decor.visibility)
        w.dialog.dismiss(); one<DateTimeFields>().dialog?.close(); idle(600)
    }

    /** Every touch in a dialog goes by the activity first (#4119), one that's hidden under the black too: neither it nor what it covers acts. */
    @Test fun aHiddenDialogGetsNoTouchByTheActivityEither() {
        val panel = Robolectric.buildActivity(DialogInputTest.Panel::class.java).setup().get()
        val view = VitroView(panel, store, 0xFF000000.toInt()).also(OpenWindows::page)
        panel.setContentView(view)
        showWindow(panel.window.decorView)
        idle()
        assertTrue(DatePickerDialog(testContext(panel, store, session = session), LocalDate.of(2026, 12, 24), { did += "date $it" }).show()); idle(600)
        val window = ShadowDialog.getLatestDialog().window!!
        fun tap() = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { a ->
            MotionEvent.obtain(0, 0, a, 240f, 400f, 0).let { window.callback.dispatchTouchEvent(it); it.recycle() }
        }
        tap()
        assertEquals("in the light the activity hears of it", 2, panel.touches.size)
        view.cover.setDark(true); panel.dark = true
        assertEquals("hidden, Android gives it none", View.GONE, window.decorView.visibility)
        tap(); idle(600)
        assertEquals("and the activity keeps one that comes all the same", emptyList<String>(), did)
        assertTrue("still there", window.decorView.parent != null)
        view.cover.setDark(false); panel.dark = false; idle(600)
        assertEquals("back with the light", View.VISIBLE, window.decorView.visibility)
        ShadowDialog.getLatestDialog().dismiss()
    }

    /** What it asked may not hold any more when Home Assistant is back. */
    @Test fun aQuestionDoesntOutliveTheConnection() {
        for (ask in listOf<() -> Open>({
            HaConfirmDialog.ask(ctx, HaConfirmDialog.Words("Sure?", "Turn off?", "Cancel", "OK"), onConfirm = { did += "confirmed" }, onDismiss = { did += "cancel" }); idle(500)
            val d = HaConfirmDialog.lastShown!!; val v = HaConfirmDialog.lastView!!
            Open(d, v.confirmButton)
        }, ::code)) {
            did.clear()
            val w = ask()
            connection.toList().forEach { it(false) }; idle(600)
            assertFalse("closed as it drops", w.showing())
            connection.toList().forEach { it(true) }; idle(600)
            runCatching { w.press() }; idle(600)
            assertEquals(listOf("cancel"), did)
            assertFalse(w.showing())
            assertEquals("nothing listens on", 0, connection.size)
        }
    }

    /** Its action's name is asked of Home Assistant first, and the view can change meanwhile. */
    @Test fun aConfirmationStillLookingUpItsWordsOpensOverNoOtherView() {
        val answers = ArrayList<() -> Unit>()
        val slow = testContext(activity, store, session = testSession(store, callWs = { _, done -> answers += { done(true, JSONObject(), null) } }))
        val action = ActionConfig.parse(JSONObject("""{"action": "perform-action", "perform_action": "light.turn_on", "confirmation": true}"""), "none")
        fun answered(): Int {
            val before = ShadowDialog.getShownDialogs().size
            while (answers.isNotEmpty()) { answers.removeAt(0)(); idle(600) }
            return ShadowDialog.getShownDialogs().size - before
        }
        HaConfirmDialog.ask(slow, action, action.confirmation!!) { did += "confirmed" }
        assertTrue("it asks", answers.isNotEmpty())
        vv.navigateToView("two"); idle()
        assertEquals("over another view", 0, answered())
        HaConfirmDialog.forget()
        HaConfirmDialog.ask(slow, action, action.confirmation!!) { did += "confirmed" }
        OpenWindows.leave(vv)
        assertEquals("over another dashboard, whose view has the same number", 0, answered())
        HaConfirmDialog.forget()
        HaConfirmDialog.ask(slow, action, action.confirmation!!) { did += "confirmed" }
        assertEquals("on the view it was asked on", 1, answered())
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertEquals(emptyList<String>(), did)
    }

    /** A script's row reads the script first. What it asks or opens is for the view it was pressed on; one with nothing to ask runs, as pressed. */
    @Test fun aScriptStillLookedUpOpensNothingOverAnotherView() {
        val services = JSONObject("""{"script": {"wash": {"fields": {}}, "clean": {"fields": {}}, "paint": {"fields": {"color": {}}}}}""")
        val answers = ArrayList<() -> Unit>()
        val info = ArrayList<String>()
        for (id in listOf("wash", "clean", "paint")) store.putLocal(EntityState("script.$id", "off", mapOf("friendly_name" to id)))
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { d, s, _, _ -> did += "$d.$s" }, openMoreInfo = { info += it },
            callWs = { m, done -> if (m.optString("type") == "get_services") answers += { done(true, services, null) } else ws(m, done) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": [{"type": "entities", "entities": [
            {"entity": "script.wash", "confirmation": {"text": "Sure?"}}, "script.clean", "script.paint"]}]}, {"path": "two", "cards": []}]}""")), null)
        idle(600)
        fun run(row: Int, away: Boolean) {
            did.clear(); info.clear()
            all(vv).filterIsInstance<TextView>().filter { it.text == HaText.ui("ui.card.script.run") }[row].performClick(); idle(300)
            if (away) vv.navigateToView("two")
            idle(300)
            // Fields are kept a minute: the next Run of that script needs no answer.
            if (answers.isNotEmpty()) answers.removeAt(0)()
            idle(600)
        }
        fun asked() = ShadowDialog.getShownDialogs().count { !shadowOf(it).hasBeenDismissed() }
        run(2, away = true)
        assertEquals("fields over another view", emptyList<String>(), info)
        vv.navigateToView("one"); idle(600)
        run(0, away = true)
        assertEquals("nor its question", 0, asked())
        assertEquals(emptyList<String>(), did)
        vv.navigateToView("one"); idle(600)
        run(1, away = true)
        assertEquals("nothing to ask", listOf("script.turn_on"), did)
        vv.navigateToView("one"); idle(600)
        run(2, away = false)
        assertEquals(listOf("script.paint"), info)
        run(0, away = false)
        assertEquals("on its own view", 1, asked())
        assertEquals(emptyList<String>(), did)
    }

    /** Its light went unavailable, say, while the panel slept: nothing brings it back. */
    @Test fun oneDismissedWhileItIsHiddenStaysGone() {
        val owners = { one<DateTimeFields>().dialog?.close(); one<TodoListCardView>().editDialog?.close(); Unit }
        for ((open, dismiss) in listOf<Pair<() -> Open, (Open) -> Unit>>(::color to { w -> w.dialog!!.dismiss() }, ::date to { w -> w.dialog!!.dismiss() }, ::date to { owners() }, { todo("Bread") } to { owners() })) {
            run {
                did.clear()
                val w = open()
                vv.cover.setDark(true)
                dismiss(w)
                idle(600)
                assertFalse("dismissed, though hidden", w.showing())
                vv.cover.setDark(false); idle(600)
                assertEquals("not back", View.GONE, w.dialog!!.window!!.decorView.let { if (it.parent == null) View.GONE else it.visibility })
                runCatching { w.press() }; idle(600)
                assertEquals(emptyList<String>(), did)
                one<DateTimeFields>().dialog?.close(); one<TodoListCardView>().editDialog?.close(); idle(600)
            }
        }
    }

    /** The press began under the black: only its release is left when the dialog is back. The next one closes it. */
    @Test fun theBackThatWokeThePanelClosesNothing() {
        val opens = listOf(::date, { todo(null) }, {
            val (from, to) = listOf(20, 24).map { LocalDate.of(2026, 12, it) }
            val days = DateRangeSelection(from, to, java.time.DayOfWeek.MONDAY, to)
            assertTrue(DateRangePicker(ctx, one<TileCardView>(), PickerPlacement(), emptyList(), days, {}, { _, _ -> did += "range" }, {}).show()); idle(600)
            ShadowDialog.getLatestDialog().let { Open(it, it.window!!.decorView) }
        })
        for ((i, open) in opens.withIndex()) for (key in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE)) {
            val what = "${listOf("date", "to-do", "date range")[i]}, ${KeyEvent.keyCodeToString(key)}"
            val w = open()
            vv.cover.setDark(true); vv.cover.setDark(false); idle(600)
            fun send(action: Int) { w.dialog!!.window!!.decorView.dispatchKeyEvent(KeyEvent(action, key)); idle(600) }
            send(KeyEvent.ACTION_UP)
            assertTrue("$what: back with the light, and still there", w.showing())
            send(KeyEvent.ACTION_DOWN); send(KeyEvent.ACTION_UP)
            assertFalse("$what: a press of its own closes it", w.showing())
        }
    }

    /** One that still looks up its words on the dashboard before must not keep the next dashboard's away. */
    @Test fun aLookupLeftBehindHoldsNoOtherConfirmationUp() {
        val answers = ArrayList<() -> Unit>()
        val slow = testContext(activity, store, session = testSession(store, callWs = { _, done -> answers += { done(true, JSONObject(), null) } }))
        val action = ActionConfig.parse(JSONObject("""{"action": "perform-action", "perform_action": "light.turn_on", "confirmation": true}"""), "none")
        val said = ActionConfig.parse(JSONObject("""{"action": "toggle", "confirmation": {"text": "Sure?"}}"""), "none")
        HaConfirmDialog.ask(slow, action, action.confirmation!!) { did += "the old one" }
        HaConfirmDialog.ask(ctx, said, said.confirmation!!) { did += "too soon" }
        assertNull("one at a time on one dashboard", HaConfirmDialog.lastShown)
        OpenWindows.leave(vv)
        HaConfirmDialog.ask(ctx, said, said.confirmation!!) { did += "the new one" }; idle(600)
        assertTrue(HaConfirmDialog.lastShown?.isShowing == true)
        while (answers.isNotEmpty()) { answers.removeAt(0)(); idle(600) }
        HaConfirmDialog.lastView!!.confirmButton.performClick(); idle(600)
        assertEquals(listOf("the new one"), did)
    }

    /** The date dialog a to-do's editor opened, both hidden, and then another page. */
    @Test fun aToDoAndItsDateBothGoWithThePage() {
        val w = todo("Bread")
        one<TodoListCardView>().editDialog!!.view!!.dateField!!.performClick(); idle(600)
        val date = ShadowDialog.getLatestDialog()
        assertTrue(date !== w.dialog && date.isShowing)
        vv.cover.setDark(true)
        OpenWindows.leave(vv); idle(600)
        assertTrue(shadowOf(date).hasBeenDismissed() && !w.showing())
        vv.cover.setDark(false); idle(600)
        assertEquals(0, ShadowDialog.getShownDialogs().count { !shadowOf(it).hasBeenDismissed() })
    }

    /** One of its views shown over the photos, say, on the same activity (#3923): only looked at, and no business of the page's windows. */
    @Test fun aSecondViewBesideThePageOpensAndClosesNothing() {
        val w = todo("Bread")
        vv.cover.set(true)
        val other = VitroView(activity, store, 0).also { v ->
            v.holdFirstBuildForStatesMs = 0
            v.useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { d, s, _, _ -> did += "$d.$s" }, callWs = ::ws)
            v.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": []}, {"path": "two", "cards": [
                {"type": "tile", "entity": "light.lamp", "tap_action": {"action": "toggle", "confirmation": {"text": "Sure?"}}},
                {"type": "entities", "entities": ["input_datetime.day"]}, {"type": "todo-list", "entity": "todo.home"}]}]}""")), "two")
        }
        activity.addContentView(other, ViewGroup.LayoutParams(480, 800)); idle(600)
        assertTrue("built", all(other).any { it is TileCardView })
        assertTrue("still open", w.showing())
        assertEquals("under the photos", View.GONE, w.dialog!!.window!!.decorView.visibility)
        fun open() = ShadowDialog.getShownDialogs().count { !shadowOf(it).hasBeenDismissed() }
        for (v in all(other)) if (v.isClickable) { v.performClick(); idle(600); assertEquals("from ${v.javaClass.simpleName}", 1, open()) }
        vv.cover.set(false); idle(600)
        assertTrue(w.showing() && w.dialog.window!!.decorView.visibility == View.VISIBLE)
    }

    /** `loadPage`: another dashboard can have the same view number. */
    @Test fun anotherPageClosesThemAll() {
        for (open in listOf(::confirmation, ::code, ::date, ::color, { todo("Bread") })) {
            did.clear()
            val w = open()
            OpenWindows.leave(vv); idle(600)
            assertFalse(w.showing())
            did -= "cancel"
            runCatching { w.press() }; idle(600)
            assertEquals(emptyList<String>(), did)
            HaConfirmDialog.forget()
        }
    }

    /** A lock's default code is looked up first, and the view can change meanwhile. */
    @Test fun aCodeStillLookingUpItsLockOpensOverNoOtherView() {
        store.putLocal(EntityState("lock.door", "locked", mapOf("friendly_name" to "Door", "code_format" to "^\\d{4}$")))
        store.putLocal(EntityState("alarm_control_panel.home", "armed_away", mapOf("friendly_name" to "Home", "code_format" to "number", "supported_features" to 3)))
        val answers = ArrayList<() -> Unit>()
        val slow = VitroView(activity, store, 0xFF000000.toInt()).also { v ->
            OpenWindows.page(v)
            v.holdFirstBuildForStatesMs = 0
            v.useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { d, s, _, _ -> did += "$d.$s" },
                callWs = { m, done -> if (m.optString("type") == "config/entity_registry/get") answers += { done(true, JSONObject(), null) } else done(true, JSONObject(), null) })
            v.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": [
                {"type": "entities", "entities": ["lock.door"]},
                {"type": "tile", "entity": "lock.door", "features": [{"type": "lock-commands"}]},
                {"type": "custom:mushroom-alarm-control-panel-card", "entity": "alarm_control_panel.home", "states": ["armed_home"]}]}, {"path": "two", "cards": []}]}""")), null)
            activity.setContentView(v); showWindow(activity.window.decorView); idle()
        }
        val presses = all(slow).filter { it.isClickable && it.isShown }
        var asked = 0
        for (p in presses) for (away in listOf(false, true)) {
            answers.clear(); HaCodeDialog.lastShown = null
            p.performClick(); idle(300)
            if (answers.isEmpty()) { slow.closeMoreInfo(); HaCodeDialog.lastShown?.dismiss(); continue }
            asked++
            if (away) slow.navigateToView("two")
            answers.toList().forEach { it() }; idle(600)
            assertEquals("another view: $away", !away, HaCodeDialog.lastShown?.isShowing == true)
            HaCodeDialog.lastShown?.dismiss()
            if (away) slow.navigateToView("one")
            idle(600)
        }
        assertTrue("$asked asked", asked >= 6)
    }

    /** Nothing in it is a question to Home Assistant. */
    @Test fun aDateOutlivesTheConnection() {
        val w = date()
        connection.toList().forEach { it(false) }; idle(600)
        connection.toList().forEach { it(true) }; idle(600)
        assertTrue(w.showing())
        w.press(); idle(600)
        assertEquals(listOf("date 2026-12-24"), did)
    }

    @Test fun noneOpensOverAHiddenDashboard() {
        for ((how, away) in ways) if (how != "another view") {
            did.clear()
            val before = ShadowDialog.getShownDialogs().count { it.isShowing }
            away(true); idle(600)
            one<TileCardView>().performClick(); idle(500)
            HaCodeDialog.ask(ctx, "text", "Disarm", onCancel = { did += "cancel" }) { did += "code" }
            assertFalse(how, DatePickerDialog(ctx, null, {}).show())
            EnergyTip.toggle(ctx, one<TileCardView>(), "Words"); idle(500)
            assertEquals(how, before, ShadowDialog.getShownDialogs().count { it.isShowing })
            assertFalse(how, EnergyTip.showing)
            assertEquals("$how: a code nobody can enter is cancelled", listOf("cancel"), did)
            away(false); idle(600)
            assertEquals("$how: nor later", before, ShadowDialog.getShownDialogs().count { it.isShowing })
            confirmation().dialog!!.dismiss()
            HaConfirmDialog.forget(); idle(600)
        }
    }
}
