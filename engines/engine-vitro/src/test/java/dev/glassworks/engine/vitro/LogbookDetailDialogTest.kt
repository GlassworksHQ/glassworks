/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BrandBadge
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.LogbookDetailView
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/** What a reader sees of an opened logbook entry ([LogbookDetailDialog]), and where its taps go (#3989). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp")
class LogbookDetailDialogTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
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

    @After fun tearDown() {
        HaDisplay.reset()
        HaConfirmDialog.ServiceNames.forget(FakeHaServer.BASE)
    }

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
    @Config(qualifiers = "w480dp-h800dp")
    fun aSecondSwipeWhileTheSheetLeavesDoesNotHoldItOverThePanel() {
        val d = open()
        val window = ShadowDialog.getLatestDialog()
        val v = d.view!!
        chain()
        before("off")
        layout(v, 480, 800)
        val at = v.panel.top + 30f
        swipe(v, at, at + 90f)
        assertFalse("the first swipe closes it", d.isOpen)
        // It starts on its way out: the finger is on it again.
        val on = v.panel.top + v.panel.translationY + 20f
        assertTrue("still in sight, at $on", on < 780f)
        touch(v, MotionEvent.ACTION_DOWN, on, 0)
        touch(v, MotionEvent.ACTION_MOVE, on + 100f, 20)
        touch(v, MotionEvent.ACTION_MOVE, on + 140f, 40)
        pass(1_000)
        assertFalse("nothing is left over the panel", window.isShowing)
    }

    private fun swipe(v: View, from: Float, to: Float) {
        touch(v, MotionEvent.ACTION_DOWN, from, 0)
        for (i in 1..4) touch(v, MotionEvent.ACTION_MOVE, from + (to - from) * i / 4, i * 15L)
        touch(v, MotionEvent.ACTION_UP, to, 65)
    }

    private fun touch(v: View, action: Int, y: Float, after: Long) {
        val event = MotionEvent.obtain(1_000L, 1_000L + after, action, 240f, y, 0)
        v.dispatchTouchEvent(event)
        event.recycle()
    }

    @Test
    fun aPageThatGoesTakesTheDetailWithItAtOnce() {
        open()
        val window = ShadowDialog.getLatestDialog()
        LogbookDetailDialog.closeFor(Robolectric.buildActivity(Activity::class.java).setup().get())
        assertTrue("another page's", window.isShowing)
        LogbookDetailDialog.closeFor(activity)
        assertFalse(window.isShowing)
        assertTrue(connection.isEmpty())
        // One already on its way out goes as well.
        open().close()
        val leaving = ShadowDialog.getLatestDialog()
        assertTrue(leaving.isShowing)
        LogbookDetailDialog.closeFor(activity)
        assertFalse(leaving.isShowing)
    }

    @Test
    fun aSecondTapWhileItLeavesDoesNothing() {
        val d = open(admin = true)
        chain()
        answer("trace/contexts", JSONObject().put("ctx", JSONObject().put("domain", "automation").put("item_id", "17").put("run_id", "r1")))
        val v = d.view!!
        val trace = v.control(HaText.ui("ui.components.logbook.view_trace"))
        val entity = v.control("Ceiling")
        entity.performClick()
        entity.performClick()
        trace.performClick()
        pass(1_000)
        assertEquals(listOf("entity light.ceiling"), went)
    }

    @Test
    fun theActionUsedIsNamedAsHomeAssistantNamesIt() {
        val e = effect.copy(contextEventType = "call_service", contextName = null, contextEntityId = null, contextId = null, contextDomain = "light",
            contextService = "turn_on", contextUserId = "u1")
        val v = open(e).view!!
        fun used(name: String) = HaText.ui("ui.dialogs.logbook_detail.action_used", "name" to name)
        assertTrue("until its words are here: ${texts(v)}", used("light.turn_on") in texts(v))
        answer("get_services", JSONObject().put("light", JSONObject().put("turn_on", JSONObject()).put("blink", JSONObject().put("name", "Blink twice"))))
        for (i in 1..2) {
            val asked = calls.last { it.message.getString("type") == "frontend/get_translations" }
            val words = if (asked.message.getString("category") == "title") "component.light.title" to "Light" else "component.light.services.turn_on.name" to "Turn on"
            asked.done(true, JSONObject().put("resources", JSONObject().put(words.first, words.second)), null)
            pass(1)
        }
        assertTrue(texts(v).toString(), used("Turn on") in texts(v))
        fun shown(service: String) = open(e.copy(contextService = service)).let { d -> texts(d.view!!).also { d.close(); pass(1_000) } }
        assertTrue("the name Home Assistant's own list has", used("Blink twice") in shown("blink"))
        assertTrue("none at all", used("light.wobble") in shown("wobble"))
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

    /** #4118: a puzzle piece stood there. Home Assistant's token for its pictures is asked for only then. */
    @Test
    fun anIntegrationHasItsPictureOnceTheTokenIsHere() {
        fun asked() = calls.filter { it.message.getString("type") == "brands/access_token" }
        open()
        chain()
        assertTrue(asked().isEmpty())
        val d = open(effect.copy(contextEventType = "call_service", contextName = null, contextEntityId = null, contextId = null,
            contextDomain = "hue", contextService = "pair"))
        val v = d.view!!
        fun pictures() = all(v).filterIsInstance<ImageView>().filter { it.javaClass == ImageView::class.java }
        assertEquals(1, asked().size)
        assertEquals("its place, still empty", 0, pictures().size)
        assertEquals(0, all(v).filterIsInstance<BrandBadge>().single().childCount)
        asked().single().done(true, JSONObject().put("token", "made-up"), null)
        pass(1)
        assertEquals(1, pictures().size)
        assertEquals("once", 1, asked().size)
        d.close()
        pass(31 * 60_000)
        assertEquals("nothing is read for a closed one", 1, asked().size)
    }

    @Test
    fun anEntryWithoutAnEntityOpensToo() {
        val note = LogbookEntry(null, "Backup", "finished", null, 1_794_499_680.5, domain = "backup")
        val said = texts(open(note).view!!)
        assertTrue(said.toString(), said.containsAll(listOf("Backup", HaText.ui("ui.dialogs.logbook_detail.event"))))
        assertFalse(stateLabel in said)
        assertFalse("no state to look up", calls.any { it.message.getString("type") == "history/history_during_period" })
    }

    /** A logbook card on the page with a row, and that row's detail open. */
    private fun cardsDetail(streams: MutableList<(JSONObject, Boolean) -> Unit>, ended: () -> Unit = {}): Pair<LogbookCardView, Dialog> {
        val session = testSession(store, subscribeWsFresh = { _, onEvent, _ -> streams += onEvent; ended }, now = { 1_794_499_800_000L })
        has("light.ceiling" to "Ceiling")
        val card = LogbookCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["light.ceiling"]}""")))
        activity.setContentView(card)
        pass(1_000)
        streams.last()(rowOfTheCard(), true)
        pass(1_000)
        all(card).last { it.hasOnClickListeners() && "On" in texts(it) }.performClick()
        pass(1_000)
        return card to ShadowDialog.getLatestDialog().also { assertTrue(it.isShowing) }
    }

    private fun rowOfTheCard() =
        JSONObject().put("events", JSONArray().put(JSONObject().put("when", 1_794_499_680.5).put("entity_id", "light.ceiling").put("state", "on")))

    @Test
    fun aNewConnectionLeavesTheCardsDetailToItsReader() {
        val streams = ArrayList<(JSONObject, Boolean) -> Unit>()
        val (_, detail) = cardsDetail(streams)
        // The connection was lost and is back: the stream starts over.
        streams.last()(rowOfTheCard(), true)
        pass(1_000)
        assertTrue("still there", detail.isShowing)
        activity.setContentView(View(activity))
        pass(1_000)
        assertFalse("gone with its card", detail.isShowing)
    }

    /** The card keeps its rows' stream a few seconds longer when it's hidden (#3834); its detail doesn't wait for that. */
    @Test
    fun aHiddenCardsDetailGoesAtOnce() {
        val streams = ArrayList<(JSONObject, Boolean) -> Unit>()
        var ended = 0
        val (card, detail) = cardsDetail(streams) { ended++ }
        card.visibility = View.GONE
        pass(1_000)
        assertFalse("it would stand over the next view", detail.isShowing)
        assertEquals("its rows' stream goes on", 0, ended)
        card.visibility = View.VISIBLE
        pass(10_000)
        assertFalse("and it doesn't come back by itself", detail.isShowing)
        assertEquals(1, streams.size)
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

    /** GeckoView's page is 474.4 px tall at 1.5 (dialog-logbook-chain-dark), its rows' 57.6 px unrounded; one of one line has 56 here. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w1280dp-h800dp-hdpi")
    fun itsRowsAddUpAsHomeAssistantsDo() {
        has("binary_sensor.motion" to "Hall motion")
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"hall","name":"Hall"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"binary_sensor.motion","ai":"hall"},{"ei":"light.ceiling","ai":"hall"},{"ei":"automation.wake_up","ai":"hall"}]}"""))
        val d = open(effect.copy(contextSource = "state of binary_sensor.motion"), admin = true)
        chain()
        answer("trace/contexts", JSONObject().put("ctx", JSONObject().put("domain", "automation").put("item_id", "17").put("run_id", "r1")))
        before("off")
        val v = d.view!!
        layout(v, 1920, 1200)
        assertEquals(texts(v).toString(), (474.4f - 1.6f) * 1.5f, v.panel.height.toFloat(), 1f)
    }

    @Test
    fun inHebrewWhatHappenedStartsFromTheRight() {
        val was = HaLocale.current
        try {
            HaLocale.set(was.copy(language = "he"), notify = false)
            val v = open().view!!
            layout(v, 1280, 800)
            val heading = all(v).filterIsInstance<TextView>().single { it.text.toString() == happened }
            assertEquals(13, (heading.parent as View).width - 24 - heading.right)
        } finally {
            HaLocale.set(was, notify = false)
        }
    }

    private fun layout(v: View, width: Int, height: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }
}
