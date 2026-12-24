/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.LogbookDetailView
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** What a reader sees of an opened logbook entry ([LogbookDetailDialog]), and where its taps go (#3989). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp")
class LogbookDetailDialogTest {
    private class Call(val message: JSONObject, val done: (Boolean, Any?, JSONObject?) -> Unit)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Call>()
    private val connection = ArrayList<(Boolean) -> Unit>()
    private val went = ArrayList<String>()
    private val store = EntityStore()

    private val effect = LogbookEntry(
        "light.ceiling", null, null, "on", 1_794_499_680.5, contextEventType = "automation_triggered", contextName = "Wake up",
        contextEntityId = "automation.wake_up", contextId = "ctx",
    )
    private val stateLabel get() = HaText.ui("ui.dialogs.logbook_detail.state")
    private val happened get() = HaText.ui("ui.dialogs.logbook_detail.what_happened")

    @After fun tearDown() = HaDisplay.reset()

    private fun context(admin: Boolean = false) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = { went += "page $it" }, openMoreInfo = { went += "opened $it" },
        replaceMoreInfo = { went += "entity $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { JSONObject() }, haUser = { JSONObject().put("is_admin", admin) },
        callWs = { msg, done -> calls += Call(msg, done) },
        watchConnection = { onChange -> connection += onChange; { connection -= onChange } },
        now = { 1_794_499_800_000L },
    )

    private fun has(vararg ids: Pair<String, String>) = ids.forEach { (id, name) -> store.putLocal(EntityState(id, "on", mapOf("friendly_name" to name))) }

    private fun open(entry: LogbookEntry = effect, admin: Boolean = false): LogbookDetailDialog {
        has("light.ceiling" to "Ceiling", "automation.wake_up" to "Wake up")
        return LogbookDetailDialog(context(admin), entry, HaLogbook.Users.NONE) { went += "left" }.also { it.show(); pass(1_000) }
    }

    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun answer(type: String, result: Any?, ok: Boolean = true) {
        calls.last { it.message.getString("type") == type }.done(ok, result, if (ok) null else JSONObject().put("code", "unauthorized"))
        pass(1)
    }

    private fun chain() = answer("logbook/get_events", JSONArray()
        .put(JSONObject().put("when", 1_794_499_680.1).put("entity_id", "automation.wake_up").put("domain", "automation").put("name", "Wake up")
            .put("message", "triggered").put("source", "time").put("context_id", "ctx"))
        .put(JSONObject().put("when", 1_794_499_680.5).put("entity_id", "light.ceiling").put("state", "on").put("context_id", "ctx")))

    private fun before(state: String) =
        answer("history/history_during_period", JSONObject().put("light.ceiling", JSONArray().put(JSONObject().put("s", state).put("lu", 1.0))))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.map { it.text.toString() }

    private inline fun <reified T : View> LogbookDetailView.any() = all(this).any { it is T }

    /** The innermost control that says [words]. */
    private fun LogbookDetailView.control(words: String) = all(this).last { it.hasOnClickListeners() && words in texts(it) }

    @Test
    fun theEntrysFactsAreThereAtOnceAndASpinnerForTheRest() {
        val v = open().view!!
        val said = texts(v)
        assertTrue(said.toString(), said.containsAll(listOf(HaText.ui("ui.dialogs.logbook_detail.title"), "Ceiling", happened)))
        assertTrue(v.any<HaSpinner>())
        assertFalse(v.any<HaAlert>())
    }

    @Test
    fun theStateIsSaidOnceAndNeverChangesUnderAReader() {
        val v = open().view!!
        assertFalse("not before it's known what it was", stateLabel in texts(v))
        chain()
        assertFalse(stateLabel in texts(v))
        before("off")
        assertTrue(texts(v).toString(), texts(v).any { it.startsWith("Off") && it.endsWith("On") })
    }

    @Test
    fun aRefusedStateLeavesTheOneTheEntryHas() {
        val v = open().view!!
        answer("history/history_during_period", null, ok = false)
        assertTrue(stateLabel in texts(v) && "On" in texts(v))
        assertFalse("somebody who may not read it sees no error", v.any<HaAlert>())
    }

    @Test
    fun nobodyWaitsLongerThanTenSeconds() {
        val v = open().view!!
        pass(8_000)
        assertTrue(v.any<HaSpinner>())
        pass(2_000)
        assertFalse(v.any<HaSpinner>())
        assertTrue(v.any<HaAlert>())
        assertFalse("no heading over nothing", happened in texts(v))
        assertTrue(stateLabel in texts(v) && "On" in texts(v))
        chain()
        assertFalse("what came late shows after all", v.any<HaAlert>())
        assertTrue(happened in texts(v))
        before("off")
        assertFalse(texts(v).toString(), texts(v).any { it.startsWith("Off") })
    }

    @Test
    fun aTapOnAnEntityClosesTheDetailBeforeItsMoreInfoOpens() {
        val d = open()
        val window = ShadowDialog.getLatestDialog()
        chain()
        d.view!!.control("Wake up").performClick()
        assertFalse("closed first", d.isOpen)
        assertEquals(listOf("entity automation.wake_up"), went)
        pass(1_000)
        assertFalse(window.isShowing)
    }

    @Test
    fun aTraceClosesWhatIsOverThePageAndGoesThere() {
        val d = open(admin = true)
        chain()
        answer("trace/contexts", JSONObject().put("ctx", JSONObject().put("domain", "automation").put("item_id", "17").put("run_id", "r1")))
        d.view!!.control(HaText.ui("ui.components.logbook.view_trace")).performClick()
        assertFalse(d.isOpen)
        assertEquals(listOf("left", "page /config/automation/trace/17?run_id=r1"), went)
    }

    @Test
    fun onlyAnAdministratorsDetailAsksForTraces() {
        open()
        assertFalse(calls.any { it.message.getString("type") == "trace/contexts" })
    }

    @Test
    fun nothingIsReadOrDrawnOnceItIsClosed() {
        val d = open()
        val asked = calls.size
        d.close()
        pass(1_000)
        assertNull(d.view)
        assertTrue("the connection is let go", connection.isEmpty())
        chain()
        before("off")
        pass(20_000)
        assertEquals(asked, calls.size)
        assertFalse(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    fun whatHasNotChangedStaysUnderTheFinger() {
        val v = open().view!!
        chain()
        before("off")
        val row = v.control("Wake up")
        pass(10_000)
        assertSame(row, v.control("Wake up"))
    }

    @Test
    fun anEntryWithoutAnEntityOpensToo() {
        val note = LogbookEntry(null, "Backup", "finished", null, 1_794_499_680.5, domain = "backup")
        val said = texts(open(note).view!!)
        assertTrue(said.toString(), said.containsAll(listOf("Backup", HaText.ui("ui.dialogs.logbook_detail.event"))))
        assertFalse(stateLabel in said)
        assertFalse("no state to look up", calls.any { it.message.getString("type") == "history/history_during_period" })
    }

    @Test
    fun aRowWithoutAnEntityIsAButtonForTalkBack() {
        val events = ArrayList<(JSONObject) -> Unit>()
        val ctx = testContext(activity, store, session = testSession(store, subscribeWs = { _, onEvent, _ -> events += onEvent; ({}) }, now = { 1_794_499_800_000L }))
        val card = LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["light.ceiling"]}""")))
        activity.setContentView(card)
        pass(1_000)
        events.last()(JSONObject().put("events", JSONArray().put(
            JSONObject().put("when", 1_794_499_680.5).put("name", "Backup").put("message", "finished").put("domain", "backup"))))
        pass(1_000)
        val row = all(card).last { it.hasOnClickListeners() && texts(it).any { t -> t.equals("finished", ignoreCase = true) } }
        assertEquals("android.widget.Button", row.createAccessibilityNodeInfo().className)
        row.performClick()
        pass(1_000)
        assertTrue("Backup" in texts(ShadowDialog.getLatestDialog().window!!.decorView))
    }

    @Test
    fun aWideWindowsDetailIsADialog() {
        val v = open().view!!
        layout(v, 1280, 800)
        assertEquals(580, v.panel.width)
        assertEquals("in the middle", 350, v.panel.left)
        assertTrue(v.panel.bottom < 800)
    }

    @Test
    @Config(qualifiers = "w480dp-h800dp")
    fun aNarrowWindowsDetailIsASheet() {
        val v = open().view!!
        layout(v, 480, 800)
        assertEquals(480, v.panel.width)
        assertEquals(800, v.panel.bottom)
    }

    private fun layout(v: View, width: Int, height: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }
}
