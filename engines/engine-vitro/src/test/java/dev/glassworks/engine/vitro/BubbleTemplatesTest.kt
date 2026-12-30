/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleTemplatesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val watchers = mutableListOf<() -> Unit>()
    private var user = "Sam"
    private val asked = mutableListOf<Ask>()

    private class Ask(val request: JSONObject, private val reply: (JSONObject) -> Unit, val reject: (JSONObject?) -> Unit) {
        var ended = false
        val vars get() = request.optJSONObject("variables")
        fun answer(value: Any) {
            reply(JSONObject().put("result", value))
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun card(body: String, gate: CardGate? = null): BubbleCardView {
        val ctx = testContext(activity, session = testSession(
            store, haUser = { JSONObject().put("name", user) },
            subscribeWs = { msg, receive, error -> Ask(msg, receive, error).let { a -> asked += a; { a.ended = true } } },
            watchToken = { w -> watchers += w; { watchers -= w } },
        ))
        val scoped = if (gate == null) ctx else VitroCardContext(ctx.session, ctx.scope.withGate(gate))
        return BubbleCardView(scoped, LovelaceParser.parseCard(JSONObject("""{"type":"custom:bubble-card", $body}""")))
    }

    private fun descendants(v: View): List<View> = if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else listOf(v)
    private fun lines(v: View) = descendants(v).filterIsInstance<BubbleTextLine>().map { it.line }

    @Test fun aRefusedSubscriptionRetriesOnlyWhileShown() {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val gate = CardGate(null, shown = true)
        val view = card(""""card_type":"button","button_type":"name","name":"{{ user }}"""", gate)
        root.addView(view)
        val loop = shadowOf(Looper.getMainLooper())
        fun seconds(n: Long) = loop.idleFor(n, java.util.concurrent.TimeUnit.SECONDS)
        for (attempt in 1..8) {
            val current = asked.last()
            current.reject(null)
            seconds(minOf(60L, 10L * attempt) - 1L)
            assertEquals(attempt, asked.size)
            seconds(1)
            assertEquals(attempt + 1, asked.size)
            assertTrue(current.ended)
        }
        asked.last().reject(null)
        loop.idle()
        gate.hide()
        seconds(120)
        assertEquals(9, asked.size)
        gate.show()
        loop.idle()
        assertEquals(10, asked.size)
        asked.last().reject(null)
        loop.idle()
        root.removeView(view)
        seconds(120)
        assertEquals(10, asked.size)
    }

    @Test fun separatorNameRepositionsItsSubButtonsWithoutResizingTheCard() {
        val view = card(""""card_type":"separator","name":"{{ user }}","sub_button":[{"icon":"mdi:fan","width":90}]""")
        val sub = view.subLayer!!.views.values.single()
        fun position(): Int {
            view.measure(View.MeasureSpec.makeMeasureSpec(104, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            return sub.left
        }
        val before = position()
        asked.single().answer("Hall")
        assertEquals(before + 30, position())
        asked.single().answer("")
        assertEquals(before, position())
    }

    @Test fun aPlainNameNeverRunsAsCode() {
        val expression = "\${state}"
        val view = card(""""card_type":"button","button_type":"name","name":"$expression"""")
        assertTrue(asked.isEmpty())
        assertTrue(expression in lines(view))
    }

    @Test fun textIsLiteralAndEachEntityHasItsOwnRequestEvenBeforeItsStateArrives() {
        val view = card(""""card_type":"button","entity":"sensor.a","name":"{{ user }}","state_content":["{{ config.entity }}"],
            "sub_button":[{"entity":"sensor.b","name":"{{ user }}","show_name":true,"state_content":["{{ config.entity }}"]}]""")
        assertEquals(3, asked.size)
        val byUser = asked.single { it.vars?.has("user") == true }
        assertEquals("render_template", byUser.request.getString("type"))
        assertFalse(byUser.request.getBoolean("strict"))
        assertEquals(1, byUser.vars!!.length())
        assertEquals("Sam", byUser.vars!!.getString("user"))
        assertTrue(lines(view).all(String::isEmpty))
        byUser.answer("<b>&amp;")
        val main = asked.single { it.vars?.optString("entity") == "sensor.a" }
        assertEquals("sensor.a", main.vars!!.getJSONObject("config").getString("entity"))
        main.answer("last_changed")
        asked.single { it.vars?.optString("entity") == "sensor.b" }.answer(12.0)
        assertTrue(lines(view).contains("<b>&amp;"))
        assertTrue(lines(view).contains("last_changed"))
        assertTrue(lines(view).contains("<b>&amp; · 12"))
        main.answer(JSONObject.NULL)
        assertFalse(lines(view).contains("last_changed"))
    }

    @Test fun userChangeAndDetachDiscardLateRepliesAndReattachRenews() {
        val view = card(""""card_type":"button","button_type":"name","name":"{{ user }}"""")
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(view)
        val first = asked.single()
        first.answer("Hello")
        user = "Alex"
        watchers.toList().forEach { it() }
        first.answer("Late")
        assertTrue(first.ended)
        assertTrue(lines(view).all(String::isEmpty))
        assertEquals("Alex", asked.last().vars!!.getString("user"))
        asked.last().answer("Hi")
        assertTrue("Hi" in lines(view))
        root.removeView(view)
        assertTrue(watchers.isEmpty())
        assertTrue(asked.all { it.ended })
        asked.last().answer("Detached")
        assertFalse("Detached" in lines(view))
        root.addView(view)
        assertTrue("keep the last answer while resubscribing", "Hi" in lines(view))
        asked.last().answer("Back")
        assertTrue("Back" in lines(view))
    }

    @Test fun separatorTemplatesWithNoVariablesDoNotSendAnEmptyDictionary() {
        val view = card(""""card_type":"separator","name":"{{ username }}","icon":"{% if 1 %}mdi:fan{% endif %}"""")
        assertEquals(2, asked.size)
        assertTrue(asked.none { it.request.has("variables") })
        asked.single { it.request.getString("template").startsWith("{{") }.answer(true)
        assertTrue(descendants(view).filterIsInstance<TextView>().any { it.text.toString() == "true" })
        val glyph = descendants(view).filterIsInstance<MdiIconView>().single()
        val icon = asked.single { it.request.getString("template").startsWith("{%") }
        assertEquals(0, glyph.layoutParams.width)
        icon.answer("mdi:fan")
        assertEquals("mdi:fan", glyph.icon)
        assertTrue(glyph.layoutParams.width > 0)
        icon.answer("")
        assertEquals(0, glyph.layoutParams.width)
    }

    @Test fun conditionalColorUpdatesKeepTheControlAndClearWhenTheBranchChanges() {
        val style = """
            ha-card {
            {% if is_state(entity, 'on') %}
            background: #ffcc80;
            {% else %}
            background: #ffcc80 !important;
            {% endif %}
            }
            .bubble-name {
            {% if is_state(entity, 'on') %}
            color: #ff0000;
            {% else %}
            color: #0000ff;
            {% endif %}
            }
        """.trimIndent()
        val view = card(""""card_type":"button","entity":"switch.fan","name":"Fan","styles":${JSONObject.quote(style)}""")
        val label = descendants(view).filterIsInstance<BubbleTextLine>().single { it.line == "Fan" }
        val query = asked.single()
        assertEquals(style, query.request.getString("template"))
        assertEquals("switch.fan", query.vars!!.getString("entity"))
        val before = label.currentTextColor
        val surface = view.background as GradientDrawable
        assertEquals(16f * activity.resources.displayMetrics.density, surface.cornerRadius, 0.01f)
        query.answer("ha-card { background: #ffcc80 } .bubble-name { color: #ff0000; }")
        assertEquals(0, surface.color!!.defaultColor)
        assertEquals(android.graphics.Color.RED, label.currentTextColor)
        query.answer("ha-card { background: #ffcc80 !important } .bubble-name { color: #0000ff; }")
        assertEquals(0xffffcc80.toInt(), surface.color!!.defaultColor)
        assertEquals(android.graphics.Color.BLUE, label.currentTextColor)
        query.answer("")
        assertEquals(before, label.currentTextColor)
        assertEquals(0, surface.color!!.defaultColor)
        assertTrue(label in descendants(view))
    }

    @Test fun liveStateAndTemplateUpdatesKeepEachOther() {
        store.putLocal(EntityState("sensor.a", "1", emptyMap()))
        val view = card(""""card_type":"button","entity":"sensor.a","state_content":["state","{{ states(entity) }}"]""")
        val query = asked.single()
        query.answer("state")
        assertTrue("1 • state" in lines(view))
        store.putLocal(EntityState("sensor.a", "2", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("2 • state" in lines(view))
        query.answer(JSONObject().put("ok", true))
        assertTrue("""2 • {"ok":true}""" in lines(view))
        assertEquals(1, asked.size)
    }
}
