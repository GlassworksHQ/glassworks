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
        // Only the subtitle can render before HA supplies a name.
        assertEquals(1, calls.size)
        assertFalse(calls.single().vars.has("user"))
        val config = calls.single().vars.getJSONObject("config")
        assertEquals("none", config.getJSONObject("title_tap_action").getString("action"))
        assertEquals("more-info", config.getJSONObject("subtitle_tap_action").getString("action"))
        assertFalse(raw.has("title_tap_action"))
        user.put("name", "Sam")
        repeat(2) { watchers.forEach { it() }; idleMainLooper() }
        assertEquals(2, calls.size)
        val first = calls.last()
        assertEquals("render_template", first.request.getString("type"))
        assertTrue(first.request.getBoolean("strict"))
        assertEquals("Hello {{ user }}", first.request.getString("template"))
        assertEquals("Sam", first.vars.getString("user"))
        assertFalse(first.vars.has("entity"))
        assertFalse(first.vars.has("area"))
        user.put("name", "Jo's \"test\"")
        watchers.forEach { it() }
        idleMainLooper()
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

    @Test fun chipsHaveAnEntityAndNoAreaAndShowTheTemplateWhenTheSubscriptionIsRejected() {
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

    /** `entity_ids: this._config.entity_id` (title-card.ts, template-chip.ts): as it's written, and not at all without one. */
    @Test fun entityIdGoesAlongAsMoreEntitiesToListenTo() {
        fun sent() = calls.also { idleMainLooper() }.map { it.request.opt("entity_ids")?.toString() }.also { calls.clear() }
        title(""""title":"{{ states('sensor.x') }}","subtitle":"{{ 1 }}","entity_id":["light.a","light.b"]""")
        assertEquals(listOf("""["light.a","light.b"]""", """["light.a","light.b"]"""), sent())
        chip(""""content":"{{ 1 }}","picture":"{{ 2 }}","entity_id":"light.a"""")
        assertEquals(listOf("light.a", "light.a"), sent())
        chip(""""content":"{{ 1 }}","entity_id":null""")
        chip(""""content":"{{ 1 }}"""")
        assertEquals(listOf(null, null), sent())
    }

    private fun title(fields: String): MushroomTitleCardView {
        val raw = JSONObject("""{"type":"custom:mushroom-title-card",$fields}""")
        return MushroomTitleCardView(ctx, LovelaceParser.parseCard(raw))
    }

    private fun height(view: View, expected: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(500f), View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals(expected.toFloat(), view.height / ctx.dp, 1f)
    }

    @Test fun aDisconnectedTitleHidesTheSourceUntilHaRejectsTheSubscription() {
        val template = "{{ states('sensor.x') }}"
        val card = title(""""title":"$template"""")
        val line = card.getChildAt(0) as TextView
        calls.single().error(null)
        idleMainLooper()
        assertTrue(line.text.isEmpty())
        assertEquals(View.GONE, line.visibility)
        calls.single().error(JSONObject().put("code", "template_error"))
        idleMainLooper()
        assertEquals(template, line.text.toString())
        assertEquals(View.VISIBLE, line.visibility)
    }

    @Test fun acceptedWithoutAnEventLeavesNoTitleChevronOrChipLabel() {
        val card = title(""""title":"{{ area }}","title_tap_action":{"action":"more-info"},"subtitle":"Lights"""")
        val chip = chip(""""content":"{{ area }}"""")
        idleMainLooper()
        assertEquals(2, calls.size)
        val line = card.getChildAt(0) as TextView
        assertEquals(View.GONE, line.visibility)
        assertTrue(line.text.isEmpty())
        assertEquals(View.GONE, chip.getChildAt(1).visibility)
        assertEquals(View.GONE, chip.getChildAt(0).visibility)
        height(card, 56)
        assertEquals(ctx.px(24f), card.getChildAt(1).top)
    }

    @Test fun spacingAppearsOnlyBetweenTwoRenderedLines() {
        val card = title(""""title":"{{ area }}","subtitle":"{{ config.subtitle }}","subtitle_tap_action":{"action":"more-info"}""")
        height(card, 32)
        calls[0].render("Hall")
        height(card, 64)
        calls[1].render("Lights")
        height(card, 96)
        assertEquals(ctx.px(8f), card.getChildAt(1).top - card.getChildAt(0).bottom)
        calls[1].render("")
        height(card, 64)
        assertEquals(View.GONE, card.getChildAt(1).visibility)
        assertTrue((card.getChildAt(1) as TextView).text.isEmpty())
        calls[0].render("")
        height(card, 32)
        calls[1].render("Lights")
        height(card, 56)
    }

    @Test fun aSilentUpdateKeepsTheLastTitleAndChipText() {
        val card = title(""""title":"{{ area }}"""")
        val chip = chip(""""content":"{{ area }}"""")
        calls[0].render("Office")
        calls[1].render("Desk")
        // A subsequent strict render failure delivers neither a new result nor a subscription rejection.
        idleMainLooper()
        height(card, 64)
        assertEquals("Office", (card.getChildAt(0) as TextView).text.toString())
        assertEquals("Desk", (chip.getChildAt(1) as TextView).text.toString())
    }

    @Test fun strictRenderingAlsoAppliesWithoutCardVariables() {
        val card = title(""""title":"Hi {{ missing }}"""")
        chip(""""content":"{{ states(entity) }}","entity":"light.desk","icon":"{{ missing }}","icon_color":"{{ missing }}"""")
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.request.getBoolean("strict") })
        height(card, 32)
    }

    @Test fun unknownWeatherKeepsAnEmptyIconBoxAndKnownWeatherDrawsAPicture() {
        assertEquals(View.INVISIBLE, chip(""""icon":"weather-night"""").getChildAt(0).visibility)
        assertNotNull((chip(""""icon":"weather-cloudy"""").getChildAt(0) as MdiIconView).picture)
    }
}
