/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDetailLoad
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookTraces
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/** What an opened logbook entry reads of Home Assistant ([LogbookDetailLoad]), and what ends it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogbookDetailLoadTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private class Call(val message: JSONObject, val done: (Boolean, Any?, JSONObject?) -> Unit) {
        val type: String = message.getString("type")
    }

    private val calls = ArrayList<Call>()
    private val connection = ArrayList<(Boolean) -> Unit>()
    private val store = EntityStore()
    private var changes = 0

    private val effect = LogbookEntry(
        "light.ceiling", null, null, "on", 1_794_499_680.5, contextEventType = "automation_triggered", contextName = "Wake up",
        contextEntityId = "automation.wake_up", contextId = "ctx",
    )

    @After fun tearDown() = HaDisplay.reset()

    private fun load(entry: LogbookEntry = effect, admin: Boolean = false, components: List<String>? = null): LogbookDetailLoad {
        val ctx = VitroCardContext(
            context = ApplicationProvider.getApplicationContext(), haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { if (components == null) JSONObject() else JSONObject().put("components", JSONArray(components)) },
            haUser = { JSONObject().put("is_admin", admin) },
            callWs = { msg, done -> calls += Call(msg, done) },
            watchConnection = { onChange -> connection += onChange; { connection -= onChange } },
        )
        return LogbookDetailLoad(ctx, entry, HaLogbook.Users.NONE) { changes++ }.also { it.start(); idle() }
    }

    private fun idle() = ShadowLooper.idleMainLooper()

    private fun states(vararg ids: String) = ids.forEach { store.putLocal(EntityState(it, "on", mapOf("friendly_name" to it.substringAfter('.')))) }

    private fun last(type: String) = calls.last { it.type == type }

    private fun answer(type: String, result: Any?) {
        last(type).done(true, result, null)
        idle()
    }

    private fun refuse(type: String, code: String) {
        last(type).done(false, null, JSONObject().put("code", code).put("message", code))
        idle()
    }

    private fun drop() {
        calls.toList().forEach { it.done(false, null, JSONObject().put("code", HaDashboardClient.DISCONNECTED)) }
        connection.toList().forEach { it(false) }
        idle()
    }

    private val run = JSONObject().put("entity_id", "automation.wake_up").put("domain", "automation").put("when", effect.whenSec - 1)
        .put("context_id", "ctx").put("item_id", "17").put("run_id", "r1").put("source", "time pattern")
    private val effectRow = JSONObject().put("entity_id", "light.ceiling").put("state", "on").put("when", effect.whenSec)
    private val rows = JSONArray().put(run).put(effectRow)
    private val before = JSONObject().put("light.ceiling", JSONArray().put(JSONObject().put("s", "off").put("lu", 1.0)))

    @Test
    fun theChainAndTheStateBeforeEachComeWhenTheyAreThere() {
        states("automation.wake_up")
        val load = load()
        assertFalse(load.stateSettled)
        answer(EVENTS, rows)
        assertEquals("automation.wake_up", load.chain!!.runRow!!.entityId)
        assertEquals(listOf("scheduled"), load.chain!!.origins.map { it.type })
        assertFalse("the state line waits, or it would say On first and Off to On later", load.stateSettled)
        answer(HISTORY, before)
        assertTrue(load.stateSettled)
        assertEquals("off", load.previousState)
        assertFalse(load.failed)
        assertEquals(2, changes)
    }

    @Test
    fun nobodyWaitsForeverForAnAnswer() {
        states("automation.wake_up")
        val load = load()
        ShadowLooper.idleMainLooper(LogbookDetailLoad.WAIT_MS - 1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(load.slow)
        assertEquals(0, changes)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(load.slow)
        assertTrue("the state is shown without the one before", load.stateSettled)
        assertNull(load.previousState)
        assertEquals(1, changes)
        // Late, the chain still tells something new. The state line stays as somebody may be reading it.
        answer(HISTORY, before)
        assertNull(load.previousState)
        assertEquals(1, changes)
        answer(EVENTS, rows)
        assertNotNull(load.chain!!.runRow)
        assertFalse(load.slow)
        assertEquals(2, changes)
    }

    @Test
    fun withoutAConnectionTheWaitEndsToo() {
        states("automation.wake_up")
        val load = load()
        drop()
        ShadowLooper.idleMainLooper(LogbookDetailLoad.WAIT_MS + 1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(load.slow)
        connection.single()(true)
        idle()
        answer(EVENTS, rows)
        assertFalse("back in time for whoever still looks", load.slow)
        assertNotNull(load.chain!!.runRow)
    }

    @Test
    fun aDetailThatIsAllThereOrClosedIsNeverSlow() {
        states("automation.wake_up")
        val there = load()
        answer(EVENTS, rows)
        answer(HISTORY, before)
        val closed = load()
        closed.stop()
        val was = changes
        ShadowLooper.idleMainLooper(LogbookDetailLoad.WAIT_MS + 1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(there.slow || closed.slow)
        assertEquals(was, changes)
        there.stop()
    }

    @Test
    fun theStateBeforeIsAskedForTheMillisecondBeforeTheEntry() {
        load()
        val message = last(HISTORY).message
        assertEquals("2026-11-12T16:08:00.499Z", message.getString("start_time"))
        assertEquals("2026-11-12T16:08:00.500Z", message.getString("end_time"))
        assertEquals("""["light.ceiling"]""", message.getJSONArray("entity_ids").toString())
        assertTrue(message.getBoolean("minimal_response") && message.getBoolean("no_attributes"))
    }

    @Test
    fun aRunHasNoStateBeforeItAndWithoutHistoryNorHasAChange() {
        assertTrue(load(LogbookCardView.parseInOrder(JSONArray().put(run)).single()).stateSettled)
        assertTrue(load(components = listOf("logbook")).stateSettled)
        assertTrue(calls.none { it.type == HISTORY })
    }

    @Test
    fun aFailedLogbookLeavesWhatTheEntryTellsAndSaysSo() {
        states("automation.wake_up")
        val load = load()
        answer(HISTORY, before)
        refuse(EVENTS, "unknown_error")
        assertTrue(load.failed)
        assertEquals("automation", load.chain!!.syntheticRun!!.type)
        assertEquals("the state before is still known", "off", load.previousState)
    }

    @Test
    fun aFailedHistoryOnlyLeavesOutTheStateBefore() {
        states("automation.wake_up")
        val load = load()
        refuse(HISTORY, "unknown_error")
        answer(EVENTS, rows)
        assertNotNull(load.chain!!.runRow)
        assertNull(load.previousState)
        assertTrue("refused is an answer", load.stateSettled)
        assertFalse(load.failed)
    }

    @Test
    fun withoutALogbookNothingIsAskedAndNothingFailed() {
        states("automation.wake_up")
        val load = load(components = listOf("light"))
        assertTrue(calls.isEmpty())
        assertEquals("automation", load.chain!!.syntheticRun!!.type)
        assertFalse(load.failed)
    }

    @Test
    fun aUserWhoIsNoAdministratorIsNeverAskedForTraces() {
        states("automation.wake_up")
        val load = load()
        assertTrue(calls.none { it.type == TRACES })
        answer(HISTORY, before)
        answer(EVENTS, rows)
        assertFalse(load.failed)
        assertNull(load.traces.ofRun(load.chain!!.runRow!!))
    }

    @Test
    fun refusedTracesAreNoError() {
        // Home Assistant can take the role away while the page is open.
        states("automation.wake_up")
        val load = load(admin = true)
        refuse(TRACES, "unauthorized")
        answer(HISTORY, before)
        answer(EVENTS, rows)
        assertFalse(load.failed)
        assertNull(load.traces.ofRun(load.chain!!.runRow!!))
        assertEquals("the refusal shows nothing new", 2, changes)
        connection.single()(true)
        idle()
        assertEquals("and isn't asked again", 1, calls.count { it.type == TRACES })
    }

    @Test
    fun tracesLinkARunToItsOwnAndTheRestToTheirContexts() {
        val load = load(admin = true)
        answer(TRACES, JSONObject().put("ctx", JSONObject().put("domain", "script").put("item_id", "lights?evening #2").put("run_id", "r9")))
        assertEquals(1, changes)
        val shared = "/config/script/trace/lights%3Fevening%20%232?run_id=r9"
        assertEquals(shared, load.traces.of("ctx"))
        assertNull(load.traces.of("ctx_2"))
        assertNull(load.traces.of(null))
        val named = LogbookCardView.parseInOrder(JSONArray().put(run)).single()
        assertEquals("/config/automation/trace/17?run_id=r1", load.traces.ofRun(named))
        assertEquals("before 2026.12 a row doesn't name its run", shared, load.traces.ofRun(named.copy(runId = null)))
        assertNull("no stored trace", load.traces.ofRun(named.copy(contextId = "ctx_2")))
        assertNull(LogbookTraces.NONE.ofRun(named))
    }

    @Test
    fun aClosedDialogTakesNoAnswerAndAsksNothingMore() {
        states("automation.wake_up")
        val load = load(effect.copy(contextId = null), admin = true)
        val asked = calls.toList()
        load.stop()
        assertTrue("it no longer hears of the connection", connection.isEmpty())
        // The runs' answer would ask for the rows of each.
        answer(EVENTS, JSONArray().put(run))
        answer(HISTORY, before)
        answer(TRACES, JSONObject().put("ctx", JSONObject().put("domain", "script").put("item_id", "a").put("run_id", "b")))
        assertEquals(asked, calls)
        assertNull(load.chain)
        assertEquals(0, changes)
    }

    @Test
    fun aClosedDialogStopsWaitingForStates() {
        val load = load()
        answer(HISTORY, before)
        answer(EVENTS, rows)
        assertNull("the automation has no state yet", load.chain)
        val was = changes
        load.stop()
        states("automation.wake_up")
        ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.SECONDS)
        assertNull(load.chain)
        assertEquals(was, changes)
    }

    @Test
    fun aLostConnectionDropsTheAnswersAndTheNextOneAsksAgain() {
        states("automation.wake_up")
        val load = load(admin = true)
        val old = calls.toList()
        drop()
        assertNull(load.chain)
        assertFalse("no error for it", load.failed)
        assertEquals(0, changes)
        assertEquals("nothing is asked without a connection", old, calls)
        connection.single()(true)
        idle()
        assertEquals("all of it is asked again", old.map { it.type }.sorted(), calls.drop(old.size).map { it.type }.sorted())
        old.first { it.type == EVENTS }.done(true, JSONArray(), null)
        old.first { it.type == HISTORY }.done(true, before, null)
        idle()
        assertFalse(load.stateSettled)
        answer(HISTORY, before)
        assertNull("an answer of the old connection is no answer", load.chain)
        answer(EVENTS, rows)
        assertNotNull(load.chain!!.runRow)
        assertFalse(load.failed)
    }

    @Test
    fun aChainThatIsReadStaysThroughAReconnect() {
        states("automation.wake_up")
        val load = load()
        answer(HISTORY, before)
        answer(EVENTS, rows)
        val asked = calls.size
        val chain = load.chain
        drop()
        connection.single()(true)
        idle()
        assertEquals(asked, calls.size)
        assertEquals(chain, load.chain)
        assertEquals(2, changes)
    }

    @Test
    fun aCauseIsNamedOnceItsEntityIsThere() {
        // The dashboard doesn't show the sensor, and core doesn't send its name: without its state HA's page would leave
        // it out, but HA's page has every state.
        val load = load(LogbookEntry("light.ceiling", null, null, "on", 100.0, contextState = "on", contextEntityId = "binary_sensor.motion", contextId = "ctx"))
        answer(HISTORY, before)
        answer(EVENTS, JSONArray())
        assertNull(load.chain)
        states("binary_sensor.motion")
        idle()
        answer(EVENTS, JSONArray().put(JSONObject().put("entity_id", "binary_sensor.motion").put("state", "on").put("when", 99.0)))
        assertEquals("motion", load.chain!!.origins.single().name)
        assertEquals(99.0, load.chain!!.triggerRow!!.whenSec, 0.0)
    }

    @Test
    fun aStateThatComesLateIsAddedToTheChainThatShows() {
        val load = load(LogbookEntry("light.ceiling", null, null, "on", 100.0, contextState = "on", contextEntityId = "binary_sensor.motion", contextId = "ctx"))
        answer(HISTORY, before)
        answer(EVENTS, JSONArray())
        ShadowLooper.idleMainLooper(4, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue("it isn't waited for forever", load.chain!!.noKnownCause)
        states("binary_sensor.motion")
        idle()
        assertNotNull("what shows stays meanwhile", load.chain)
        answer(EVENTS, JSONArray())
        answer(EVENTS, JSONArray())
        assertEquals("motion", load.chain!!.origins.single().name)
        assertEquals(3, changes)
    }

    private companion object {
        const val EVENTS = "logbook/get_events"
        const val HISTORY = "history/history_during_period"
        const val TRACES = "trace/contexts"
    }
}
