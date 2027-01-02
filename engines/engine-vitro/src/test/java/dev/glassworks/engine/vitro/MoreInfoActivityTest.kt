/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RecorderHeading
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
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
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/**
 * HA's Activity section in Vitro's More Info sheet (`ha-more-info-logbook`, frontend 20261125.1): where it shows, the
 * `logbook/event_stream` subscription and how its messages page in, what a row says, its cause, and what a tap does.
 * The parity cases `more-info-activity-*` compare the drawn section with HA's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoActivityTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** 2026-11-12 10:08 in Chicago, as the parity harness's fixed instant. */
    private var now = 1_794_499_680_000L
    private val nowSec = now / 1000.0

    private class Sub(val message: () -> JSONObject, val onEvent: (JSONObject, Boolean) -> Unit, val onError: (JSONObject?) -> Unit) {
        var closed = false
    }

    private val subs = ArrayList<Sub>()
    private val calls = ArrayList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
    private val handedOff = ArrayList<Triple<String, String, String>>()
    private val navigated = ArrayList<String>()
    private val watched = ArrayList<String>()

    @After fun tearDown() = HaDisplay.reset()

    private fun context(
        store: EntityStore, admin: Boolean = false, components: List<String>? = null, fontScale: Float = 1f,
        vars: Map<String, String> = emptyMap(),
    ) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(fontScale = fontScale, vars = vars),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = { navigated += it }, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { if (components == null) JSONObject() else JSONObject().put("components", JSONArray(components)) },
        haUser = { JSONObject().put("is_admin", admin) },
        watchEntity = { watched += it },
        callWs = { msg, done -> calls += msg to done },
        subscribeWsFresh = { message, onEvent, onError ->
            val sub = Sub(message, onEvent, onError)
            subs += sub
            ({ sub.closed = true })
        },
        now = { now },
    )

    private fun idle() = ShadowLooper.idleMainLooper()

    /** The Activity section's subscription (the history section has its own). */
    private fun logbook(): Sub = subs.single { it.message().getString("type") == "logbook/event_stream" }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun store(vararg states: EntityState) = EntityStore().apply { states.forEach(::putLocal) }

    private fun door(state: String = "off") = EntityState(DOOR, state, mapOf("device_class" to "door", "friendly_name" to "Front Door"))

    private fun open(
        store: EntityStore, id: String, admin: Boolean = false, components: List<String>? = null, fontScale: Float = 1f,
    ): MoreInfoSheet {
        val sheet = MoreInfoSheet(context(store, admin, components, fontScale)) {}
        sheet.inFrontend = { entity, view, reason -> handedOff += Triple(entity, view, reason) }
        activity.setContentView(sheet)
        sheet.show(id)
        idle()
        return sheet
    }

    private fun row(entityId: String, state: String?, agoSec: Double, vararg extra: Pair<String, Any?>) =
        JSONObject().put("entity_id", entityId).put("when", nowSec - agoSec).apply {
            if (state != null) put("state", state)
            extra.forEach { (k, v) -> put(k, v) }
        }

    private fun message(vararg rows: JSONObject, partial: Boolean = true) = message(rows.asList(), partial)

    private fun message(rows: List<JSONObject>, partial: Boolean = true) =
        JSONObject().put("events", JSONArray(rows)).put("start_time", nowSec - 86_400).put("end_time", nowSec).apply {
            if (partial) put("partial", true)
        }

    private fun MoreInfoSheet.activityView() = all(this).filterIsInstance<MoreInfoLogbookView>().single()

    @Test fun removalDropsOnlyActivityAndRestoringTheStateRestartsIt() {
        val states = store(door())
        val sheet = open(states, DOOR)
        val history = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()
        val feed = logbook()
        states.putLocal(door("unavailable"))
        idle()
        assertTrue(sheet.activityView().isShown && !feed.closed)
        states.clear()
        states.markSnapshot(emptySet())
        idle()
        assertTrue("the old stream stops", feed.closed)
        assertFalse("Activity" in texts(sheet))
        assertTrue(history.isShown)
        states.putLocal(door("on"))
        idle()
        assertTrue(sheet.activityView().isShown)
        assertTrue(history === all(sheet).filterIsInstance<MoreInfoHistoryView>().single())
        val live = subs.single { !it.closed && it.message().getString("type") == "logbook/event_stream" }
        feed.onEvent(message(row(DOOR, "off", 120.0)), true)
        live.onEvent(message(row(DOOR, "on", 60.0)), true)
        idle()
        assertEquals("on", sheet.activityView().rows.single().second.state)
    }

    // ---- Where it shows ----

    @Test
    fun incompleteRecorderHeadingsKeepTheirMeasuredHeight() {
        val heading = RecorderHeading(context(store(door())))
        val width = View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
        fun layout() {
            heading.measure(width, View.MeasureSpec.UNSPECIFIED)
            heading.layout(0, 0, heading.measuredWidth, heading.measuredHeight)
            assertEquals(heading.measuredHeight.toFloat(), heading.exactHeightPx, 0f)
        }
        layout()
        heading.addView(TextView(activity), 200, 40)
        layout()
        heading.addView(View(activity), 100, 48)
        layout()
        heading.removeAllViews()
        heading.addView(View(activity), 200, 36)
        heading.addView(TextView(activity), 100, 32)
        layout()
    }

    @Test
    fun activityUsesSeparateHeadingBodyAndTimeSizes() {
        val vars = mapOf(
            "ha-font-size-m" to "20px", "ha-font-size-xl" to "23px", "ha-font-size-s" to "13px",
            "ha-font-weight-medium" to "700", "ha-font-weight-normal" to "300",
        )
        val ctx = context(store(door()), fontScale = 20f / 14f, vars = vars)
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(DOOR)
        idle()
        logbook().onEvent(message(row(DOOR, "on", 60.0)), true)
        idle()
        val view = sheet.activityView()
        val labels = all(view).filterIsInstance<TextView>()
        fun size(text: String) = labels.single { it.text.toString() == text }.textSize / ctx.dp
        assertEquals(23f, size("Activity"), 0.01f)
        assertEquals(20f, size("Show more"), 0.01f)
        assertEquals(20f, size("Open"), 0.01f)
        assertEquals(13f, size(LogbookCardView.timeText(now - 60_000)), 0.01f)
        val date = labels.single { it is ExactHeight }
        assertSame(VitroFonts.system(700), date.typeface)
        assertSame(VitroFonts.system(700), labels.single { it.text.toString() == "Activity" }.typeface)
        for (text in listOf("Show more", "Open", LogbookCardView.timeText(now - 60_000))) {
            assertSame(text, VitroFonts.system(300), labels.single { it.text.toString() == text }.typeface)
        }
        assertEquals(20f, date.textSize / ctx.dp, 0.01f)
        assertEquals(48f * ctx.dp, (date as ExactHeight).exactHeightPx, 0.01f)
    }

    @Test
    fun aBinarySensorsDefaultDialogHasTheActivitySectionAfterItsHistory() {
        val sheet = open(store(door()), DOOR)
        val shown = texts(sheet)
        assertTrue(shown.toString(), shown.indexOf("History") in 0 until shown.indexOf("Activity"))
        assertEquals("logbook/event_stream", logbook().message().getString("type"))
    }

    @Test
    fun aNumericSensorAndACounterHaveNoActivitySection() {
        // computeShowLogBookComponent: continuous domains and numeric sensors log nothing worth reading.
        val temp = EntityState("sensor.attic", "21", mapOf("unit_of_measurement" to "°C"))
        val power = EntityState("sensor.oven", "0", mapOf("device_class" to "power"))
        val counter = EntityState("counter.visits", "3", emptyMap())
        val config = JSONObject()
        assertFalse(HaLogbook.shows(temp.entityId, temp, config))
        assertFalse(HaLogbook.shows(power.entityId, power, config))
        assertFalse(HaLogbook.shows(counter.entityId, counter, config))
        assertFalse("a camera", HaLogbook.shows("camera.door", EntityState("camera.door", "idle", emptyMap()), config))
        assertFalse("no state yet", HaLogbook.shows(DOOR, null, config))
        // An enum or text sensor, a tracker, a number: logged.
        assertTrue(HaLogbook.shows("sensor.washer", EntityState("sensor.washer", "idle", mapOf("device_class" to "enum")), config))
        assertTrue(HaLogbook.shows("device_tracker.phone", EntityState("device_tracker.phone", "home", emptyMap()), config))
        assertTrue(HaLogbook.shows("number.volume", EntityState("number.volume", "5", mapOf("unit_of_measurement" to "%")), config))
        val sheet = open(store(temp), temp.entityId)
        assertFalse("Activity" in texts(sheet))
        assertTrue(subs.none { it.message().getString("type") == "logbook/event_stream" })
    }

    /** An automation's Activity says what set it off: an entity the dashboard needn't have. It stood there by its id. */
    @Test
    fun whatSetAnAutomationOffIsAskedForAndGetsItsName() {
        val store = store(EntityState("automation.hall", "on", mapOf("friendly_name" to "Hall lights")))
        val sheet = open(store, "automation.hall")
        // An automation has a dialog of its own: its Activity is behind its History button.
        all(sheet).single { it.contentDescription == "History" }.performClick()
        idle()
        logbook().onEvent(message(row("automation.hall", null, 60.0, "domain" to "automation", "name" to "Hall lights",
            "message" to "triggered by state of binary_sensor.motion", "source" to "state of binary_sensor.motion")), true)
        idle()
        fun said() = all(sheet.activityView()).flatMap { listOfNotNull((it as? TextView)?.text?.toString(), it.contentDescription?.toString()) }
        assertTrue("${said()}", said().any { "binary_sensor.motion" in it })
        assertTrue("$watched", "binary_sensor.motion" in watched)
        store.putLocal(EntityState("binary_sensor.motion", "on", mapOf("device_class" to "motion", "friendly_name" to "Hall motion")))
        idle()
        assertTrue("${said()}", said().any { "Hall motion" in it } && said().none { "binary_sensor.motion" in it })
    }

    @Test
    fun whatTheRowsNameIsLetGoWithTheList() {
        val followed = ArrayList<String>()
        val session = testSession(now = { now }, followWhile = { ids -> followed += ids; ({ followed -= ids }) }, subscribeWsFresh = { message, onEvent, onError ->
            val sub = Sub(message, onEvent, onError)
            subs += sub
            ({ sub.closed = true })
        })
        val view = MoreInfoLogbookView(testContext(activity, session.store, session = session, viewIndex = -1), "automation.hall", true, { _, _ -> }, {})
        val box = android.widget.FrameLayout(activity).apply { addView(view) }
        activity.setContentView(box)
        idle()
        logbook().onEvent(message(row("automation.hall", null, 60.0, "domain" to "automation", "name" to "Hall lights",
            "message" to "triggered by state of binary_sensor.motion", "source" to "state of binary_sensor.motion")), true)
        idle()
        assertEquals(listOf("binary_sensor.motion"), followed)
        box.removeView(view)
        idle()
        assertEquals(emptyList<String>(), followed)
    }

    /** A hundred rows are drawn at once, and a few show: only what those name is asked for, and more as the list scrolls. */
    @Test
    fun onlyWhatTheRowsInViewNameIsAskedFor() {
        val store = store(EntityState("automation.hall", "on", mapOf("friendly_name" to "Hall lights")))
        val sheet = open(store, "automation.hall")
        // An automation has a dialog of its own: its Activity is behind its History button.
        all(sheet).single { it.contentDescription == "History" }.performClick()
        idle()
        logbook().onEvent(message((100 downTo 1).map { row("automation.hall", null, 60.0 * it, "domain" to "automation", "name" to "Hall lights",
            "message" to "triggered by state of binary_sensor.motion_$it", "source" to "state of binary_sensor.motion_$it") }), true)
        idle()
        fun asked() = watched.count { it.startsWith("binary_sensor.motion_") }
        val first = asked()
        assertTrue("$first of 100", first in 1..20)
        assertTrue("the newest", "binary_sensor.motion_1" in watched && "binary_sensor.motion_100" !in watched)
        // The list in its box, or on a small screen the sheet round it.
        val own = all(sheet.activityView()).filterIsInstance<android.widget.ScrollView>().single()
        val scroller = generateSequence<View>(own) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first { it.canScrollVertically(1) }
        scroller.scrollTo(0, scroller.getChildAt(0).height)
        idle()
        // What the next frame does.
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroller.viewTreeObserver, "dispatchOnScrollChanged")
        idle()
        assertTrue("the oldest, once it's in view", "binary_sensor.motion_100" in watched)
        assertTrue("${asked()} of 100", asked() < 50)
    }

    @Test
    fun withoutHasLogbookIntegrationThereIsNoActivitySection() {
        val sheet = open(store(door()), DOOR, components = listOf("history", "binary_sensor"))
        assertFalse("Activity" in texts(sheet))
        assertTrue(subs.none { it.message().getString("type") == "logbook/event_stream" })
    }

    @Test
    fun theHistoryTabOfALightShowsItsActivityToo() {
        // ha-more-info-history-and-logbook: a domain with a dialog of its own has both behind its History button.
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff"))
        val sheet = open(store(light), light.entityId)
        assertFalse("the controls have no Activity", "Activity" in texts(sheet))
        all(sheet).single { it.contentDescription == "History" }.performClick()
        idle()
        assertTrue(texts(sheet).containsAll(listOf("History", "Activity")))
        assertEquals("light.desk", logbook().message().getJSONArray("entity_ids").getString(0))
    }

    @Test
    fun historyAddsActivityOnTheFirstStateWithoutRestartingTheChart() {
        val store = store()
        val id = "light.desk"
        val sheet = open(store, id, components = listOf("history", "logbook"))
        sheet.historyTabButton.performClick()
        idle()
        val history = subs.single { it.message().getString("type") == "history/stream" }
        assertFalse("Activity" in texts(sheet))
        val light = EntityState(id, "on", mapOf("supported_color_modes" to listOf("onoff")))
        store.putLocal(light)
        idle()
        assertTrue("Activity" in texts(sheet))
        val activity = logbook()
        assertEquals(id, activity.message().getJSONArray("entity_ids").getString(0))
        store.putLocal(light.copy(state = "off"))
        idle()
        assertTrue(sheet.isShowingHistory)
        assertEquals(history, subs.single { it.message().getString("type") == "history/stream" })
        assertFalse(history.closed)
        assertEquals(activity, logbook())
        sheet.dismiss()
        assertTrue(activity.closed)
    }

    @Test
    fun theHistoryTabShowsBackButtonHidesHistoryAndReturnsOnBack() {
        // #2338: HA's ha-more-info-dialog replaces Close with ha-icon-button-prev (back_to_info) and hides header
        // action buttons (including History) when _currView === "history"; tapping Back or pressing KEYCODE_BACK
        // returns to Controls without dismissing the sheet.
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff"))
        val sheet = open(store(light), light.entityId)
        val body = all(sheet.surface).filterIsInstance<android.widget.ScrollView>().single().getChildAt(0)
        val controlsPad = listOf(body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom)
        val close = all(sheet).single { it.contentDescription == "Close" }
        val history = sheet.historyTabButton
        assertEquals(View.VISIBLE, history.visibility)
        assertEquals("Close", close.contentDescription)

        history.performClick()
        idle()
        assertTrue("sheet switched to history", sheet.isShowingHistory)
        assertEquals("History button hidden on History tab", View.GONE, history.visibility)
        assertEquals("Back to info", close.contentDescription)
        assertFalse("sheet stays open on History tab", sheet.isDismissed)

        // Calling performClick on the hidden History button does not toggle back to Controls.
        history.performClick()
        idle()
        assertTrue("History button only opens History, never toggles back", sheet.isShowingHistory)
        assertFalse("sheet stays open after redundant History click", sheet.isDismissed)

        close.performClick()
        idle()
        assertFalse("tapping Back returns to Controls", sheet.isShowingHistory)
        assertFalse("tapping Back does not dismiss sheet", sheet.isDismissed)
        assertEquals("History button visible again on Controls", View.VISIBLE, history.visibility)
        assertEquals("Close", close.contentDescription)
        assertEquals("tapping Back restores Controls body padding", controlsPad, listOf(body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom))

        // Pressing KEYCODE_BACK on History tab also returns to Controls without dismissing.
        history.performClick()
        idle()
        assertTrue(sheet.isShowingHistory)
        sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        idle()
        assertFalse(sheet.isShowingHistory)
        assertFalse(sheet.isDismissed)
        assertEquals(View.VISIBLE, history.visibility)
    }

    @Test
    fun escapeOnTheHistoryTabDismissesTheSheetWhileBackReturnsToControls() {
        // In HA 20261125.1 the chevron calls _goBack (and Android Back mirrors it), while Escape closes the dialog.
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff"))
        val sheet = open(store(light), light.entityId)
        val history = sheet.historyTabButton

        history.performClick()
        idle()
        assertTrue("sheet switched to history", sheet.isShowingHistory)

        // KEYCODE_BACK returns to Controls without dismissing.
        sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
        sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        idle()
        assertFalse("Back on History tab returns to Controls", sheet.isShowingHistory)
        assertFalse("Back on History tab must not dismiss the sheet", sheet.isDismissed)

        // KEYCODE_ESCAPE on History dismisses the sheet instead of returning to Controls.
        history.performClick()
        idle()
        assertTrue("sheet switched back to history", sheet.isShowingHistory)
        sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
        sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ESCAPE))
        idle()
        assertTrue("Escape on History tab must dismiss the sheet", sheet.isDismissed)
    }

    @Test
    fun historyStreamErrorClearsSettledEmptySoAnErrorIsNeverTreatedAsLoaded() {
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff"))
        val sheet = open(store(light), light.entityId)
        sheet.historyTabButton.performClick()
        idle()
        val historySub = subs.single { it.message().getString("type") == "history/stream" }
        val historyView = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()

        // First response: empty history settles as settledEmpty = true.
        historySub.onEvent(JSONObject().put("states", JSONObject().put("light.desk", JSONArray())), true)
        idle()
        assertTrue("empty history result settles as empty", historyView.settledEmpty)

        // Subsequent stream error ("Unable to load history") must clear settledEmpty so VitroDump doesn't stop waiting.
        historySub.onError(JSONObject().put("code", "timeout").put("message", "timed out"))
        idle()
        assertFalse("error after empty result must clear settledEmpty", historyView.settledEmpty)
    }

    @Test
    fun theRowsAreWrittenAgainOnceTheDomainsStateWordsArrive() {
        // The sheet follows an entity no card does: its domain's words come with that subscription, after the stream's
        // first rows. HA's "Away" replaces the raw state once they're in (device parity run, activity-device-tracker).
        val id = "device_tracker.robin_phone"
        val s = store(EntityState(id, "home", mapOf("friendly_name" to "Robin's Phone", "source_type" to "gps")))
        val sheet = open(s, id)
        logbook().onEvent(message(row(id, "not_home", 600.0)), true)
        idle()
        assertFalse(texts(sheet.activityView()).toString(), "Away" in texts(sheet.activityView()))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.device_tracker.entity_component._.state.not_home", "Away")
            .put("component.device_tracker.entity_component._.state.home", "Home")), true, listOf("device_tracker"))
        s.renotifyAll()
        idle()
        assertTrue(texts(sheet.activityView()).toString(), "Away" in texts(sheet.activityView()))
    }

    // ---- The subscription ----

    @Test
    fun itSubscribesForTheLast24HoursToAYearAheadAsHasLogbookDoes() {
        open(store(door()), DOOR)
        val msg = logbook().message()
        assertEquals("2026-11-11T16:08:00.000Z", msg.getString("start_time"))
        assertEquals("2027-11-12T16:08:00.000Z", msg.getString("end_time"))
        assertEquals(JSONArray(listOf(DOOR)).toString(), msg.getJSONArray("entity_ids").toString())
        // A non-administrator's page reads no user list.
        assertTrue(calls.isEmpty())
    }

    @Test
    fun anAdministratorsSectionReadsHasUsersForTheirNames() {
        open(store(door()), DOOR, admin = true)
        assertEquals("config/auth/list", calls.single().first.getString("type"))
    }

    @Test
    fun itSpinsUntilTheFirstMessageThenSaysNoActivityFound() {
        val sheet = open(store(door()), DOOR)
        assertFalse("No activity found." in texts(sheet))
        logbook().onEvent(message(), true)
        idle()
        assertTrue("No activity found." in texts(sheet))
    }

    @Test
    fun historyInPartsThenLiveRowsStayNewestFirst() {
        val sheet = open(store(door()), DOOR)
        val sub = logbook()
        // The window's history comes oldest first, in parts (`partial`), then an empty message ends it.
        sub.onEvent(message(row(DOOR, "on", 3 * 3600.0), row(DOOR, "off", 3 * 3600.0 - 300)), true)
        sub.onEvent(message(row(DOOR, "on", 3600.0)), false)
        sub.onEvent(message(partial = false), false)
        // A live row, newer than all.
        sub.onEvent(message(row(DOOR, "off", 60.0), partial = false), false)
        idle()
        val shown = sheet.activityView().rows.map { it.second.state }
        assertEquals(listOf("off", "on", "off", "on"), shown)
        assertEquals(listOf("Closed", "Open", "Closed", "Open"), texts(sheet.activityView()).filter { it == "Open" || it == "Closed" })
    }

    @Test
    fun mergeFollowsHasRulesForNewerOlderAndInBetweenRows() {
        fun e(ago: Double) = LogbookEntry(DOOR, null, null, "on", nowSec - ago)
        val current = listOf(e(100.0), e(200.0), e(300.0))
        // An empty message changes nothing.
        assertEquals(current, HaLogbook.merge(current, emptyList(), null))
        // Older ones (oldest first as sent) go under.
        assertEquals(listOf(100.0, 200.0, 300.0, 400.0, 500.0), HaLogbook.merge(current, listOf(e(500.0), e(400.0)), null).map { nowSec - it.whenSec })
        // Rows in between are sorted in.
        assertEquals(listOf(100.0, 150.0, 200.0, 300.0), HaLogbook.merge(current, listOf(e(150.0)), null).map { nowSec - it.whenSec })
        // Rows older than the window go when new ones come.
        assertEquals(listOf(50.0, 100.0), HaLogbook.merge(current, listOf(e(50.0)), nowSec - 150).map { nowSec - it.whenSec })
    }

    @Test
    fun aReconnectStartsTheListOverFromTheNewWindow() {
        val sheet = open(store(door()), DOOR)
        val sub = logbook()
        sub.onEvent(message(row(DOOR, "on", 600.0)), true)
        idle()
        assertEquals(1, sheet.activityView().rows.size)
        // The new connection replays the window: its first message replaces the list rather than doubling it.
        sub.onEvent(message(row(DOOR, "on", 600.0)), true)
        idle()
        assertEquals(1, sheet.activityView().rows.size)
    }

    @Test
    fun atMostAHundredRowsShow() {
        val sheet = open(store(door()), DOOR)
        val rows = (0 until 120).map { i -> row(DOOR, if (i % 2 == 0) "on" else "off", 80_000.0 - i * 600) }
        logbook().onEvent(message(rows), true)
        idle()
        assertEquals(MoreInfoLogbookView.MAX_ENTRIES, sheet.activityView().rows.size)
    }

    @Test
    fun aRejectedSubscriptionSaysTheLogbookCouldntLoad() {
        val sheet = open(store(door()), DOOR)
        logbook().onError(JSONObject().put("code", "unknown_error").put("message", "x"))
        idle()
        assertTrue(texts(sheet).toString(), texts(sheet).any { it.startsWith("Could not load activity") })
    }

    @Test
    fun closingTheSheetEndsTheSubscription() {
        val sheet = open(store(door()), DOOR)
        sheet.dismiss()
        idle()
        activity.setContentView(View(activity))
        idle()
        assertTrue(logbook().closed)
    }

    // ---- What a row says ----

    @Test
    fun aRowSaysTheStateAsHaFormatsIt() {
        val s = store(door(), EntityState("button.bell", "2026-11-12T16:00:00+00:00", emptyMap()),
            EntityState("event.doorbell", "2026-11-12T16:00:00+00:00", mapOf("event_types" to listOf("ring"))))
        fun value(e: LogbookEntry) = HaLogbook.value(e, s::get)?.text
        assertEquals("Open", value(LogbookEntry(DOOR, null, null, "on", nowSec)))
        // A button pressed at the row's time; a restored button's timestamp isn't a press.
        val pressed = EntityStore.parseIsoEpochSeconds("2026-11-12T16:00:00+00:00")!!
        assertEquals("Pressed", value(LogbookEntry("button.bell", null, null, "2026-11-12T16:00:00+00:00", pressed)))
        assertEquals("Event detected", value(LogbookEntry("event.doorbell", null, null, "2026-11-12T16:00:00+00:00", pressed)))
        assertEquals("ring", value(LogbookEntry("event.doorbell", null, null, "2026-11-12T16:00:00+00:00", pressed, eventType = "ring")))
        // An automation's run row: HA's own word, not core's English.
        assertEquals("Triggered", value(LogbookEntry("automation.night", null, "triggered by time", null, nowSec, domain = "automation")))
        assertEquals("Ran", value(LogbookEntry("script.bed", null, "started", null, nowSec, domain = "script")))
    }

    @Test
    fun aMessageNamingAnEntityShowsItsName() {
        val s = store(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch")))
        assertEquals("turned on by Porch", HaLogbook.messageText("turned on by light.porch", s::get))
        assertEquals("was unplugged", HaLogbook.messageText("was unplugged", s::get))
    }

    // ---- Causes ----

    @Test
    fun aRowsCauseIsTheRunOverTheUserThenTheUserThenTheContext() {
        val users = HaLogbook.Users.of(listOf(EntityState("person.robin", "home", mapOf("user_id" to "u1", "friendly_name" to "Robin"))),
            JSONArray(listOf(JSONObject().put("id", "u2").put("name", "Node-RED").put("system_generated", false),
                JSONObject().put("id", "u3").put("name", "Home Assistant Cloud").put("system_generated", true))))
        val s = store()
        fun cause(e: LogbookEntry) = HaLogbook.rowCause(e, users, s::get)
        // A person's user: their initials badge.
        val byRobin = cause(LogbookEntry(DOOR, null, null, "on", nowSec, contextUserId = "u1", contextEventType = "call_service", contextDomain = "light"))!!
        assertEquals("user" to "Robin", byRobin.type to byRobin.name)
        assertNull(HaLogbook.causeIcon(byRobin))
        assertEquals("R", HaLogbook.initials(byRobin.name))
        // HA's cloud user: its cloud icon.
        val cloud = cause(LogbookEntry(DOOR, null, null, "on", nowSec, contextUserId = "u3"))!!
        assertEquals("mdi:link-variant", HaLogbook.causeIcon(cloud, JSONObject().put("version", "2026.12.0")))
        assertEquals("a cloud before (#4099)", "mdi:cloud", HaLogbook.causeIcon(cloud, JSONObject().put("version", "2026.11.3")))
        assertEquals("by its new name", "mdi:link-variant", HaLogbook.causeIcon(cloud.copy(name = "Home Assistant Link")))
        // An automation that ran on a user's behalf wins over the user.
        val run = cause(LogbookEntry(DOOR, null, null, "on", nowSec, contextUserId = "u1", contextEventType = "automation_triggered",
            contextEntityId = "automation.morning", contextName = "Morning"))!!
        assertEquals("automation" to "Morning", run.type to run.name)
        assertEquals("mdi:robot", HaLogbook.causeIcon(run))
        // An automation's own row, triggered on a schedule.
        val timed = cause(LogbookEntry("automation.morning", null, "triggered by time", null, nowSec, domain = "automation", source = "time"))!!
        assertEquals("mdi:clock-outline", HaLogbook.causeIcon(timed))
        // A state change of another entity.
        val state = cause(LogbookEntry("automation.morning", null, "triggered", null, nowSec, domain = "automation", source = "state of binary_sensor.front"))!!
        assertEquals("state" to "binary_sensor.front", state.type to state.entityId)
        assertEquals("mdi:state-machine", HaLogbook.causeIcon(state))
        // No cause at all.
        assertNull(cause(LogbookEntry(DOOR, null, null, "on", nowSec)))
    }

    @Test
    fun aNonAdminSeesThePersonsNameEvenWhenNoCardFollowsThePerson() {
        // HA's frontend names the user from `hass.states`, which holds every person; the dashboard follows only the
        // door. The section follows the persons HA's registry lists, and names the row once Robin's state lands.
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "person.robin"))
            .put(JSONObject().put("ei", DOOR))))
        val s = store(door())
        val sheet = open(s, DOOR)
        // The persons, and the sheet's own entity (followed whether or not a card does).
        assertEquals(listOf("person.robin", DOOR), watched)
        logbook().onEvent(message(row(DOOR, "on", 60.0, "context_user_id" to "u1", "context_event_type" to "call_service",
            "context_domain" to "cover", "context_service" to "open_cover")), true)
        idle()
        // No user known yet: the row has no cause badge.
        assertFalse(texts(sheet.activityView()).toString(), "R" in texts(sheet.activityView()))
        s.putLocal(EntityState("person.robin", "home", mapOf("user_id" to "u1", "friendly_name" to "Robin")))
        idle()
        // Robin's `ha-user-badge`: their initials.
        assertTrue(texts(sheet.activityView()).toString(), "R" in texts(sheet.activityView()))
        // HA's registry again (its display data re-sent): a person followed already isn't asked for twice.
        s.renotifyAll()
        idle()
        assertEquals(listOf("person.robin", DOOR), watched)
    }

    @Test
    fun anIntegrationWithoutAnIconHasItsPicture() {
        val s = store()
        val viaHue = HaLogbook.rowCause(LogbookEntry(DOOR, null, null, "on", nowSec, contextEventType = "call_service", contextDomain = "hue"),
            HaLogbook.Users.NONE, s::get)!!
        assertEquals(HaLogbook.PICTURE, HaLogbook.causeIcon(viaHue))
        // A domain HA has a fallback icon for draws it.
        val viaLight = HaLogbook.rowCause(LogbookEntry(DOOR, null, null, "on", nowSec, contextEventType = "call_service", contextDomain = "light"),
            HaLogbook.Users.NONE, s::get)!!
        assertEquals("mdi:lightbulb", HaLogbook.causeIcon(viaLight))
    }

    /** #4118: it was handed to Home Assistant's own dialog before. */
    @Test
    fun aRowAnIntegrationCausedIsDrawnHere() {
        val sheet = open(store(door()), DOOR)
        logbook().onEvent(message(row(DOOR, "on", 60.0, "context_event_type" to "call_service", "context_domain" to "hue")), true)
        idle()
        assertTrue(handedOff.toString(), handedOff.isEmpty())
        assertEquals(1, sheet.activityView().rows.size)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun timeChipMinimumTracksALargerTheme() = checkTimeChip("24", 1.25f, 4.5f)

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun timeChipMinimumTracksASmallerTheme() = checkTimeChip("12", 0.75f, 6f)

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anEnlargedTimeKeepsItsSixEmAndTheInlineValueWraps() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(timeFormat = "12"), notify = false)
            val ctx = context(store(door()), vars = mapOf("ha-font-size-s" to "20px"))
            val sheet = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet)
            sheet.show(DOOR)
            idle()
            logbook().onEvent(message(row(DOOR, "on", 60.0)), true)
            idle()
            val entry = sheet.activityView().rows.single().first
            entry.measure(View.MeasureSpec.makeMeasureSpec(Math.round(264f * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            entry.layout(0, 0, entry.measuredWidth, entry.measuredHeight)
            val labels = all(entry).filterIsInstance<TextView>()
            val value = labels.single { it.text.toString() == "Open" }
            val time = labels.single { it.text.toString() == LogbookCardView.timeText(now - 60_000) }
            assertEquals(1, time.lineCount)
            assertTrue(time.width >= Math.round(6f * time.textSize))
            assertTrue(value.width > 0 && value.lineCount > 1)
            assertTrue(entry.height >= Math.round(value.lineCount * value.textSize * 1.6f))
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    @Config(qualifiers = "384dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun activityCentersTheTimeAboveTheDividerExceptOnTheLastRow() = checkActivityRows(2)

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun activityRoundsTheValueAboveTheOnePixelDivider() = checkActivityRows(1)

    private fun checkActivityRows(divider: Int) {
        val sheet = open(store(door()), DOOR)
        logbook().onEvent(message(row(DOOR, "on", 60.0), row(DOOR, "off", 120.0)), true)
        idle()
        val rows = sheet.activityView().rows
        assertEquals(2, rows.size)
        rows.forEachIndexed { index, (entry, event) ->
            entry.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            entry.layout(0, 0, entry.measuredWidth, entry.measuredHeight)
            val time = LogbookCardView.timeText((event.whenSec * 1000).toLong())
            val chip = all(entry).filterIsInstance<TextView>().single { it.text.toString() == time }
            val border = if (index == 0) divider else 0
            val value = all(entry).filterIsInstance<TextView>().single { it !== chip && it.text.isNotEmpty() }
            if (divider == 1) {
                // 40 CSS px minus the divider, with a 14 × 1.6 CSS px line centered inside.
                assertEquals(60, entry.height)
                assertEquals("value $index", 13, value.top)
            }
            assertEquals("row $index", (entry.height - border - chip.height) / 2, chip.top)
        }
    }

    private fun checkTimeChip(format: String, scale: Float, em: Float) {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(timeFormat = format), notify = false)
            val sheet = open(store(door()), DOOR, fontScale = scale)
            logbook().onEvent(message(row(DOOR, "on", 60.0)), true)
            idle()
            val entry = sheet.activityView().rows.single().first
            val time = LogbookCardView.timeText(now - 60_000)
            val chip = all(entry).filterIsInstance<TextView>().single { it.text.toString() == time }
            assertEquals("minimum time width", Math.round(em * 12f * scale * 1.5f), chip.minWidth)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    // ---- Taps ----

    @Test
    fun aRowsTapOpensItsDetailOverTheSheet() {
        val states = store(door())
        val sheet = open(states, DOOR)
        logbook().onEvent(message(row(DOOR, "on", 60.0)), true)
        idle()
        val (row, _) = sheet.activityView().rows.single()
        assertTrue(row.isClickable)
        // TalkBack: the value and the time (HA's formatTimeWithSeconds, in HA's zone).
        assertEquals("Open, " + LogbookCardView.timeText(now - 60_000), row.contentDescription.toString())
        row.performClick()
        idle()
        val detail = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(detail.isShowing)
        assertTrue(handedOff.isEmpty())
        states.clear()
        states.markSnapshot(emptySet())
        idle()
        assertFalse("Activity" in texts(sheet))
        assertTrue("the selected entry stays open after the entity disappears", detail.isShowing)
        // The sheet closed from elsewhere takes the detail along: no window of it stays over the dashboard.
        sheet.dismiss()
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(detail.isShowing)
    }

    @Test @Config(qualifiers = "w400dp-h720dp-port-mdpi")
    fun growingTheHistoryTabCapsActivityWithoutResubscribing() = checkActivityResize(400, 720)

    @Test @Config(qualifiers = "w720dp-h800dp-port-mdpi")
    fun shrinkingTheHistoryTabUncapsActivityWithoutResubscribing() = checkActivityResize(720, 400)

    private fun checkActivityResize(start: Int, end: Int) {
        val light = EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("onoff")))
        val sheet = open(store(light), light.entityId)
        sheet.historyTabButton.performClick()
        idle()
        val feed = logbook()
        feed.onEvent(message(List(10) { row(light.entityId, if (it % 2 == 0) "on" else "off", 60.0 + it) }), true)
        idle()
        val scroll = all(sheet.activityView()).filterIsInstance<android.widget.ScrollView>().single()
        fun check(width: Int, height: Int) {
            sheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, width, height)
            val capped = width > 450 && height > 500
            if (capped) assertEquals(250, scroll.height) else assertTrue("height was ${scroll.height}", scroll.height > 250)
            assertEquals(capped, scroll.isVerticalScrollBarEnabled)
            assertTrue(feed === logbook() && !feed.closed)
        }
        check(start, 800)
        check(end, 800)
        check(720, 500)
        check(720, 501)
        check(450, 800)
    }

    @Test fun showMoreKeepsTheRangeFromWhenTheSectionOpened() {
        for (history in listOf(true, false)) {
            val sheet = open(store(door()), DOOR)
            val section = if (history) all(sheet).filterIsInstance<MoreInfoHistoryView>().single() else sheet.activityView()
            val link = all(section).filterIsInstance<TextView>().single { it.text.toString() == "Show more" }
            val href = if (history) MoreInfoHistoryView.showMoreHref(DOOR, now) else MoreInfoLogbookView.showMoreHref(DOOR, now)
            now += 86_400_000L
            link.performClick()
            assertEquals(href, navigated.last())
        }
    }

    @Test
    fun showMoreGoesToTheLogbookFromTheStartOfYesterday() {
        val sheet = open(store(door()), DOOR)
        all(sheet.activityView()).filterIsInstance<TextView>().single { it.text.toString() == "Show more" }.performClick()
        assertEquals(1, navigated.size)
        assertTrue(navigated.single(), navigated.single().startsWith("/logbook?entity_id=binary_sensor.front_door&start_date="))
        assertTrue(navigated.single().endsWith("&back=1"))
    }

    @Test
    fun theStreamRequestIsTheCardsAndHasTheSameShape() {
        // One request builder for the card and the section: HA's subscribeLogbook.
        val msg = LogbookCardView.streamRequest(listOf(DOOR), 24, now)
        assertEquals(setOf("type", "start_time", "end_time", "entity_ids"), msg.keys().asSequence().toSet())
    }

    private companion object {
        const val DOOR = "binary_sensor.front_door"
    }
}
