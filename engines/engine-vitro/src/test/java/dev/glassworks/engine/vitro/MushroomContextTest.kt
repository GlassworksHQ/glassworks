/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomContextTest {
    private class Call(val request: JSONObject, val event: (JSONObject) -> Unit, val error: (JSONObject?) -> Unit) {
        var closed = false
        val vars get() = request.getJSONObject("variables")
        fun render(value: String) {
            event(JSONObject().put("result", value))
            idleMainLooper()
        }
    }

    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val user = JSONObject()
    private val calls = mutableListOf<Call>()
    private val watchers = mutableSetOf<() -> Unit>()
    private val ctx by lazy {
        testContext(activity, session = testSession(
            haUser = { user },
            watchToken = { changed -> watchers += changed; { watchers -= changed } },
            subscribeWs = { msg, event, error ->
                val call = Call(msg, event, error)
                calls += call
                ({ call.closed = true })
            },
        ))
    }

    private fun chip(fields: String): ViewGroup {
        val raw = JSONObject("""{"type":"custom:mushroom-chips-card","chips":[{"type":"template",$fields}]}""")
        return MushroomChipsCardView(ctx, LovelaceParser.parseCard(raw)).getChildAt(0) as ViewGroup
    }

    @Test fun titleUsesTheSignedInNameAndDefaultActionsAndDropsStaleResults() {
        val raw = JSONObject("""{"type":"custom:mushroom-title-card","title":"Hello {{ user }}",
            "subtitle":"{{ config.subtitle_tap_action.action }}","subtitle_tap_action":{"action":"more-info"}}""")
        val title = MushroomTitleCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(title)
        assertEquals(2, calls.size)
        val first = calls.first()
        assertEquals("render_template", first.request.getString("type"))
        assertTrue(first.request.getBoolean("strict"))
        assertEquals("Hello {{ user }}", first.request.getString("template"))
        assertFalse(first.vars.has("entity"))
        assertFalse(first.vars.has("area"))
        val config = calls[1].vars.getJSONObject("config")
        assertEquals("none", config.getJSONObject("title_tap_action").getString("action"))
        assertEquals("more-info", config.getJSONObject("subtitle_tap_action").getString("action"))
        assertFalse(raw.has("title_tap_action"))
        user.put("name", "Jo's \"test\"")
        repeat(2) { watchers.forEach { it() }; idleMainLooper() }
        assertTrue(first.closed)
        assertEquals(3, calls.size)
        assertEquals(user.getString("name"), calls.last().vars.getString("user"))
        calls.last().render("Hello Jo")
        first.render("Late")
        val label = title.getChildAt(0) as TextView
        assertEquals("Hello Jo", label.text.toString())
        activity.setContentView(View(activity))
        assertTrue(watchers.isEmpty())
        assertTrue(calls.all { it.closed })
        calls.last().render("Detached")
        assertEquals("Hello Jo", label.text.toString())
    }

    @Test fun chipsHaveAnEntityAndNoAreaAndShowTheTemplateOnStrictError() {
        user.put("name", "Sam")
        val view = chip(""""entity":"light.desk","content":"{{ area }}","icon":"{{ config.icon }}","icon_color":"{{ user }}"""")
        assertEquals(3, calls.size)
        for (call in calls) {
            assertTrue(call.request.getBoolean("strict"))
            assertEquals("light.desk", call.vars.getString("entity"))
            assertFalse(call.vars.has("area"))
            assertEquals("Sam", call.vars.getString("user"))
            val config = call.vars.getJSONObject("config")
            assertEquals("toggle", config.getJSONObject("tap_action").getString("action"))
            assertEquals("more-info", config.getJSONObject("hold_action").getString("action"))
        }
        calls.first().error(JSONObject())
        idleMainLooper()
        assertEquals("{{ area }}", (view.getChildAt(1) as TextView).text.toString())
        val icon = view.getChildAt(0) as MdiIconView
        calls[1].render("weather-sunny")
        calls[2].render("red")
        assertNotNull(icon.picture)
        calls[1].render("weather-night")
        assertEquals(View.INVISIBLE, icon.visibility)
        assertNull(icon.picture)
        calls[1].render("mdi:desk")
        assertEquals(View.VISIBLE, icon.visibility)
        assertEquals("mdi:desk", icon.icon)
        calls[1].render("")
        assertEquals(View.GONE, icon.visibility)
    }

    @Test fun unknownWeatherKeepsAnEmptyIconBoxAndKnownWeatherDrawsAPicture() {
        assertEquals(View.INVISIBLE, chip(""""icon":"weather-night"""").getChildAt(0).visibility)
        assertNotNull((chip(""""icon":"weather-cloudy"""").getChildAt(0) as MdiIconView).picture)
    }
}
