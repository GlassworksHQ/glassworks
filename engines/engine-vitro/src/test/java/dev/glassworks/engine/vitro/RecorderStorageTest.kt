/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderStorage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        val port = object : dev.glassworks.engine.PagePort {
            override val url = "$first/history"
            override val topLevel = true
            override fun post(message: JSONObject) {}
        }
        storage.connect(first, port)
        var replies = 0
        storage.mount(first) { assertNull(it); replies++ }
        shadowOf(main).idleFor(java.time.Duration.ofMillis(200))
        storage.frontend("$first/logbook")
        shadowOf(main).idleFor(java.time.Duration.ofMillis(50))
        assertEquals(1, replies)
        storage.close()
    }

    @Test fun disconnectSettlesThePendingLeaveAndMountOnce() {
        val port = object : dev.glassworks.engine.PagePort {
            override val url = "$first/history"
            override val topLevel = true
            override fun post(message: JSONObject) {}
        }
        storage.connect(first, port)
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
