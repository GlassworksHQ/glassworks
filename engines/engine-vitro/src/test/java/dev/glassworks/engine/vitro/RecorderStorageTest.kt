/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderEdit
import dev.glassworks.engine.vitro.panels.RecorderFilters
import dev.glassworks.engine.vitro.panels.RecorderStorage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecorderStorageTest {
    private val engine = RecordingEngine()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = Looper.getMainLooper()
    private val storage = RecorderStorage(Handler(main), { false }) { engine.open(activity, it, Color.TRANSPARENT) }
    private val first = "http://homeassistant.local"
    private val second = "$first:8123"

    private val sent = mutableListOf<JSONObject>()

    private fun connectedPort() = object : dev.glassworks.engine.PagePort {
        override val url = "$first/history"
        override val topLevel = true
        override fun post(message: JSONObject) { sent += message }
    }.also { storage.connect(first, it) }

    private fun read(origin: String): String? {
        var id: String? = null
        storage.mount(origin) { id = it?.applyTo(HistoryQuery.of("/history", 0))?.entityIds?.single() }
        return id
    }

    @Test fun alternatingPortsStaySeparateAndOnlyHaEditingOneInvalidatesThatSnapshot() {
        val ids = listOf("light.one", "light.two", "light.changed").iterator()
        engine.recorderResponse = { it(JSONObject().put("historyPickedValue", """{"entity_id":"${ids.next()}"}""")) }
        read(first)
        shadowOf(main).idle()
        read(second)
        shadowOf(main).idle()
        repeat(5) {
            assertEquals("light.one", read(first))
            assertEquals("light.two", read(second))
        }
        storage.frontend("$first/todo")
        assertEquals("light.one", read(first))
        storage.frontend("$first/history")
        read(first)
        shadowOf(main).idle()
        assertEquals("light.changed", read(first))
        assertEquals("light.two", read(second))
        assertEquals(3, engine.recorderReads.size)
        storage.close()
    }

    @Test fun aFailedReadDoesNotPreventTheNextMountFromReadingSuccessfully() {
        engine.recorderResponse = { it(null) }
        read(first)
        shadowOf(main).idle()
        engine.recorderResponse = { it(JSONObject().put("historyPickedValue", """{"entity_id":"light.recovered"}""")) }
        val results = mutableListOf<String?>()
        storage.mount(first) { results += it?.applyTo(HistoryQuery.of("/history", 0))?.entityIds?.single() }
        shadowOf(main).idle()
        assertEquals(listOf("light.recovered"), results)
        assertEquals(2, engine.recorderReads.size)
        assertEquals("light.recovered", read(first))
        storage.close()
    }

    @Test fun switchingOriginsClosesTheOldSessionBeforeOpeningAnotherAndTimeoutReleasesIt() {
        val calls = mutableListOf<String>()
        val reader = RecorderStorage(Handler(main), { false }) {
            calls += "open"
            object : dev.glassworks.engine.Page by RecordingPage(activity) {
                override fun close() { calls += "close" }
            }
        }
        reader.mount(first) { error("cancelled mount answered") }
        shadowOf(main).idle()
        reader.mount(second) { assertNull(it); calls += "timeout" }
        shadowOf(main).idle()
        assertEquals(listOf("open", "close", "open"), calls)
        shadowOf(main).idleFor(java.time.Duration.ofMillis(250))
        assertEquals(2, calls.count { it == "close" })
        assertEquals(1, calls.count { it == "timeout" })
        reader.close()
    }

    @Test fun routerChangesCannotExtendAnOpenBeyondTheDeadline() {
        connectedPort()
        var replies = 0
        storage.mount(first) { assertNull(it); replies++ }
        shadowOf(main).idleFor(java.time.Duration.ofMillis(200))
        storage.frontend("$first/logbook")
        shadowOf(main).idleFor(java.time.Duration.ofMillis(50))
        assertEquals(1, replies)
        storage.close()
    }

    @Test fun disconnectSettlesThePendingLeaveAndMountOnce() {
        connectedPort()
        var restarts = 0
        var replies = 0
        storage.leave { restarts++ }
        storage.mount(first) { assertNull(it); replies++ }
        storage.disconnect()
        assertEquals(1, replies)
        assertEquals("restart outside the port callback", 0, restarts)
        storage.disconnect()
        shadowOf(main).idleFor(java.time.Duration.ofMillis(RecorderStorage.MOUNT_MS))
        assertEquals(1, restarts)
        assertEquals(1, replies)
        storage.close()
    }

    @Test fun aNewMountJoinsTheLastReadButIgnoresAnEarlierAnswerAndAnUnrelatedPort() {
        val requests = mutableListOf<Int>()
        fun port() = object : dev.glassworks.engine.PagePort {
            override val url = "$first/history"
            override val topLevel = true
            override fun post(message: JSONObject) { requests += message.getInt("seq") }
        }
        val actual = port()
        storage.connect(first, actual)
        var restarts = 0
        storage.leave { restarts++ }
        var replies = 0
        storage.mount(first) { org.junit.Assert.assertNotNull(it); replies++ }
        assertEquals(2, requests.size)
        fun reply(seq: Int) = JSONObject().put("type", "recorder").put("seq", seq).put("json", "{}")
        storage.message(actual, reply(requests.first()))
        storage.message(port(), reply(requests.last()))
        shadowOf(main).idle()
        assertEquals(0, replies)
        assertEquals(0, restarts)
        storage.message(actual, reply(requests.last()))
        shadowOf(main).idle()
        assertEquals(1, replies)
        assertEquals(1, restarts)
        assertEquals(0, engine.recorderReads.size)
        storage.close()
    }

    @Test fun aLiveEditWaitsForItsOwnReadbackWithoutStartingAnotherSession() {
        val port = connectedPort()
        val query = HistoryQuery.of("/history", 0)
        val edit = RecorderEdit.targets(query, mapOf("entity_id" to listOf("light.porch")))
        val replies = mutableListOf<String?>()
        storage.write(first, edit) { replies += it?.applyTo(query)?.entityIds?.single() }
        val request = sent.last()
        assertEquals("writeRecorder", request.getString("type"))
        val patch = request.getJSONObject("patch")
        assertEquals(1, patch.length())
        assertEquals("light.porch", JSONObject(patch.getString("historyPickedValue")).getString("entity_id"))
        val reply = JSONObject().put("type", "recorder").put("written", true).put("json", patch.toString())
        storage.message(port, reply.put("seq", sent.first().getInt("seq")))
        shadowOf(main).idleFor(java.time.Duration.ofMillis(RecorderStorage.MOUNT_MS))
        assertTrue("a busy HA page still has time to answer", replies.isEmpty())
        storage.message(port, reply.put("seq", request.getInt("seq")))
        assertEquals(listOf("light.porch"), replies)
        assertTrue(engine.recorderReads.isEmpty())
    }

    @Test fun missingAcknowledgementInvalidatesTheSnapshotAndNeverReplaysTheEdit() {
        read(first)
        shadowOf(main).idle()
        val q = HistoryQuery.of("/history", 0)
        val edit = RecorderEdit.clear(q)
        engine.recorderResponse = { }
        var replies = 0
        storage.write(first, edit) { assertNull(it); replies++ }
        shadowOf(main).idleFor(java.time.Duration.ofMillis(RecorderStorage.MOUNT_MS))
        assertEquals("a warm write can outlast a mount", 0, replies)
        shadowOf(main).idleFor(java.time.Duration.ofMillis(3999 - RecorderStorage.MOUNT_MS))
        assertEquals(0, replies)
        shadowOf(main).idleFor(java.time.Duration.ofMillis(1))
        assertEquals(1, replies)
        assertEquals(1, engine.recorderWrites.size)
        engine.recorderResponse = { it(JSONObject()) }
        read(first)
        shadowOf(main).idle()
        assertEquals(2, engine.recorderReads.size)
        assertEquals(1, engine.recorderWrites.size)
    }

    @Test fun warmEditsReadBackJustTheChangedPanelAndNeverStartAColdRuntime() {
        val q = HistoryQuery.of("/logbook", 0)
        val edit = RecorderEdit.clear(q)
        val cold = RecorderStorage(Handler(main), { false }, { false }) { error("cold start") }
        var failed = false
        cold.write(first, edit) { failed = it == null }
        assertTrue(failed)
        val values = JSONObject().put("logbookPickedValue", "{}").put("logbookSourceFilters", "{}")
        values.put("historyPickedValue", """{"entity_id":"light.porch"}""")
        engine.recorderResponse = { it(values) }
        var saved = false
        storage.write(first, edit) { saved = it != null }
        shadowOf(main).idle()
        assertTrue(saved)
        assertEquals("light.porch", read(first))
        assertEquals(setOf("logbookPickedValue", "logbookSourceFilters"),
            engine.recorderWrites.single().getJSONObject("patch").keys().asSequence().toSet())
        storage.write(first, RecorderEdit.targets(q, mapOf("entity_id" to listOf("light.other")))) { saved = it != null }
        shadowOf(main).idle()
        assertTrue("a readback with a different value is not success", !saved)
    }

    @Test fun filtersOmitEmptyKeysAndRemovingAnEntityKeepsTheArray() {
        val q = HistoryQuery.of("/logbook?entity_id=light.porch,light.desk", 0)
        val change = RecorderEdit.targets(q, mapOf("entity_id" to listOf("light.desk")))
        val value = JSONObject(change.patch.getString("logbookPickedValue"))
        assertEquals("light.desk", value.getJSONArray("entity_id").getString(0))
        val filters = RecorderEdit.filters(q, RecorderFilters(causes = listOf("other")))
        assertEquals(1, filters.patch.length())
        assertEquals("""{"causes":["other"]}""", filters.patch.getString("logbookSourceFilters"))
    }

    @Test fun aLatePortCannotStartACancelledWrite() {
        val update = RecorderEdit.clear(HistoryQuery.of("/history", 0))
        val host = dev.glassworks.engine.vitro.panels.RecorderStorageHost(first, { false }, update, { false }) {
            error("cancelled")
        }
        host.onConnect(object : dev.glassworks.engine.PagePort {
            override val url = host.url
            override val topLevel = true
            override fun post(message: JSONObject) { error("late write") }
        })
    }

    @Test fun aMountDuringAnEditNeverInheritsTheWriteDeadline() {
        connectedPort()
        storage.write(first, RecorderEdit.clear(HistoryQuery.of("/history", 0))) { error("left the panel") }
        var restarts = 0
        storage.leave { restarts++ }
        var replies = 0
        storage.mount(first) { assertNull(it); replies++ }
        shadowOf(main).idleFor(java.time.Duration.ofMillis(RecorderStorage.MOUNT_MS))
        assertEquals(1, replies)
        assertEquals(1, restarts)
        shadowOf(main).idleFor(java.time.Duration.ofSeconds(4))
        assertEquals(1, replies)
        assertEquals(1, restarts)
        assertEquals("the initial read and one write", 2, sent.size)
    }

    @Test fun joiningALiveEditKeepsTheEarlierDeadlineAndIgnoresItsLateAck() {
        val port = connectedPort()
        val clock = shadowOf(main)
        val edit = RecorderEdit.clear(HistoryQuery.of("/history", 0))
        for (elapsed in listOf(0L, 3900L)) {
            storage.write(first, edit) { error("navigation replaced the edit callback") }
            val write = sent.last()
            clock.idleFor(java.time.Duration.ofMillis(elapsed))
            var replies = 0
            storage.mount(first) { assertNull(it); replies++ }
            val wait = minOf(RecorderStorage.MOUNT_MS, 4000L - elapsed)
            clock.idleFor(java.time.Duration.ofMillis(wait - 1))
            assertEquals(0, replies)
            clock.idleFor(java.time.Duration.ofMillis(1))
            assertEquals(1, replies)
            storage.mount(first) { org.junit.Assert.assertNotNull(it); replies++ }
            val ack = JSONObject().put("type", "recorder").put("written", true)
                .put("json", edit.patch.toString()).put("seq", write.getInt("seq"))
            storage.message(port, ack)
            assertEquals("late write cannot satisfy a new read", 1, replies)
            storage.message(port, JSONObject().put("seq", sent.last().getInt("seq")).put("json", "{}"))
            assertEquals(2, replies)
        }
    }

    @Test fun aFinalReadNeverReplacesAnUnconfirmedEdit() {
        val port = connectedPort()
        val change = RecorderEdit.clear(HistoryQuery.of("/history", 0))
        var replies = 0
        var restarts = 0
        storage.write(first, change) { assertNull(it); replies++ }
        storage.leave { restarts++ }
        assertEquals("one initial read and one edit", 2, sent.size)
        storage.message(port, JSONObject().put("type", "recorder").put("seq", sent.last().getInt("seq")).put("json", "{}"))
        shadowOf(main).idle()
        assertEquals(1, replies)
        assertEquals(1, restarts)
    }

    @Test fun signOutDiscardsPendingMount() {
        var reply: ((JSONObject?) -> Unit)? = null
        engine.recorderResponse = { reply = it }
        var delivered: Boolean? = null
        storage.mount(first) { delivered = true }
        shadowOf(main).idle()
        storage.close()
        reply!!(JSONObject())
        shadowOf(main).idleFor(java.time.Duration.ofSeconds(6))
        assertNull(delivered)
    }
}
