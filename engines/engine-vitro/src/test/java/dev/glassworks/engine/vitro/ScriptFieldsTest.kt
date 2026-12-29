/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScriptFieldsTest {
    private fun capture(data: JSONObject) = ScriptFields.capture("script.ask", data)

    @Test fun valuesAreFrozenAtTheTapAndOnlyLiveKeysRemain() {
        val input = JSONObject("""{"old":4,"flag":false,"level":0,"choice":[null,2,"a",{"key":true}]}""")
        val copy = capture(input)!!
        input.put("flag", true)
        val live = JSONObject("""{"flag":{},"level":{},"choice":{}}""")
        val result = JSONObject(copy.declared(live)!!.take()!!)
        val nested = result.getJSONArray("choice")
        assertTrue(result.length() == 3 && !result.has("old") && !result.getBoolean("flag") && result.getInt("level") == 0)
        assertTrue(nested.isNull(0) && nested.getInt(1) == 2 && nested.getString(2) == "a" && nested.getJSONObject(3).getBoolean("key"))
        assertTrue(copy.take() == null)
    }

    @Test fun nothingLeftToFillInIsNoPrefill() {
        val live = JSONObject("""{"flag":{}}""")
        for (data in listOf("{}", """{"old":4}""")) {
            val copy = capture(JSONObject(data))!!
            assertTrue(data, copy.declared(live) == null && copy.take() == null)
        }
    }

    @Test fun malformedOrOverBudgetMeansNoPrefillEvenForTheOtherKeys() {
        fun accepts(value: Any) = capture(JSONObject().put("ok", 1).put("also", value)) != null
        for (key in listOf("__proto__", "constructor", "prototype")) assertTrue(!accepts(JSONObject().put(key, true)))
        assertTrue(!accepts("é".repeat(8192)) && !accepts("\uD800"))
        assertTrue(!accepts(object { override fun toString(): String = error("unexpected conversion") }))
        val keys = JSONObject()
        repeat(64) { keys.put("field$it", false) }
        assertTrue(capture(keys) != null && capture(keys.put("extra", false)) == null)
        val items = JSONArray()
        repeat(509) { items.put(it) }
        assertTrue(accepts(items) && !accepts(items.put(0)))
        var nested = JSONArray()
        repeat(7) { nested = JSONArray().put(nested) }
        assertTrue(accepts(nested) && !accepts(JSONArray().put(nested)))
    }

    @Test fun anotherPressSupersedesTheEarlierReadAndALateFormIsBlank() {
        val forms = ScriptForms(Handler(Looper.getMainLooper()))
        val data = JSONObject().put("message", "Welcome")
        val first = forms.begin("script.first", data)
        val next = forms.begin("script.next", data)
        forms.finish(first, data) { error("stale form") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        var blank = false
        forms.finish(next, data) { blank = it == null }
        assertTrue(blank)
    }
}
