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
        storage.warm(first)
        storage.warm(second)
        shadowOf(main).idle()
        repeat(5) {
            assertEquals("light.one", read(first))
            assertEquals("light.two", read(second))
        }
        storage.frontend("$first/todo")
        assertEquals("light.one", read(first))
        storage.frontend("$first/history")
        storage.warm(first)
        shadowOf(main).idle()
        assertEquals("light.changed", read(first))
        assertEquals("light.two", read(second))
        assertEquals(3, engine.recorderReads.size)
        storage.close()
    }

    @Test fun signOutDiscardsBothPrewarmAndPendingMount() {
        var reply: ((JSONObject?) -> Unit)? = null
        engine.recorderResponse = { reply = it }
        storage.warm(first)
        shadowOf(main).idle()
        var delivered: Boolean? = null
        storage.mount(first) { delivered = true }
        storage.close()
        reply!!(JSONObject())
        shadowOf(main).idleFor(java.time.Duration.ofSeconds(6))
        assertNull(delivered)
    }
}
