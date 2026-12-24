/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.cards.AttributeLink
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.EntityRowSupport.RowMode
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

/** What `ha-attribute-value` shows in a way Vitro doesn't ([AttributeValues]), and a row's hidden state box ([RowMode.EMPTY]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AttributeValuesTest {
    private fun view(vararg cards: String): ViewConfig = LovelaceParser.parseView(0, JSONObject("""{"cards": [${cards.joinToString()}]}"""))

    @Test fun aLinkAndAnObjectAreToldFromText() {
        for (link in listOf("http://example.org", "https://example.org/a?b=c", "https:example.org")) assertTrue(link, AttributeValues.isLink(link))
        for (text in listOf("httpd is up", "http", "https://", "ftp://example.org", "see http://example.org", "HTTP://example.org", "")) assertFalse(text, AttributeValues.isLink(text) || AttributeValues.isObject(text))
        assertTrue(AttributeValues.isObject(mapOf("a" to 1)))
        assertTrue("`[1, {}]`", AttributeValues.isObject(listOf(1, emptyMap<String, Any>())))
        assertTrue("a list in a list is an object too", AttributeValues.isObject(listOf(listOf(1))))
        for (plain in listOf(listOf("off", "heat"), emptyList<Any>(), 5, true, null)) assertFalse("$plain", AttributeValues.isObject(plain) || AttributeValues.isLink(plain))
    }

    /** GeckoView breaks an address after a slash, but not between `:` and `//` or before a digit that a number precedes. */
    @Test fun anAddressBreaksAfterItsSlashes() {
        fun broken(text: String, width: Int) = AttributeLink.broken(text, width) { a, b -> (b - a).toFloat() }
        assertEquals("https://example.org/\nnews", broken("https://example.org/news", 22))
        assertEquals("https://\nexample.org/\nnews", broken("https://example.org/news", 12))
        assertEquals("https://example.org/news", broken("https://example.org/news", 24))
        assertEquals("a piece too long stays whole", "https://\nexample.org", broken("https://example.org", 5))
        assertEquals("a hyphen ends a piece too, as in the row's own width", "https://\nexample.org/\nliving-room-\nlamp", broken("https://example.org/living-room-lamp", 12))
        assertEquals("so does a question mark (#4115)", "https://\nexample.org/news?\npage=two", broken("https://example.org/news?page=two", 18))
        assertEquals("a slash before a number doesn't (#4116)", "https://\nexample.org/2026-11-09/\nlog", broken("https://example.org/2026-11-09/log", 24))
    }

    /** `homeassistant.local/` in a row with less room runs past it on its one line: Android would break it again. */
    @Test fun aPieceTooLongForItsRowStaysOnOneLine() {
        val view = GeckoUnderlineText(RuntimeEnvironment.getApplication()).apply {
            text = "https://homeassistant.local/news"
            underlineAll = true
            layoutParams = ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        }
        val room = ceil(view.paint.measureText("homeassistant.local/")).toInt() - 5
        AttributeLink.wrap(view, room)
        view.measure(View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(listOf(room + 5, 3), listOf(view.measuredWidth, view.lineCount))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        AttributeLink.wrap(view, room)
        assertFalse("a second pass at the same width asks for no layout", view.isLayoutRequested)
        AttributeLink.wrap(view, 0)
        view.measure(View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(1, view.lineCount)
    }

    @Test fun theViewIsDecidedByWhatTheAttributeHoldsNow() {
        var link: Any? = "Morning news"
        val states = { id: String -> if (id == "sensor.a") EntityState(id, "on", mapOf("x" to link, "y" to "text")) else null }
        val card = view("""{"type": "entity", "entity": "sensor.a", "attribute": "x"}""")
        val row = view("""{"type": "vertical-stack", "cards": [{"type": "entities", "entities": ["light.a", {"type": "conditional", "conditions": [], "row": {"type": "attribute", "entity": "sensor.a", "attribute": "x"}}]}]}""")
        val timed = view("""{"type": "entities", "entities": [{"type": "attribute", "entity": "sensor.a", "attribute": "x", "time_format": "relative"}]}""")
        val other = view("""{"type": "entity", "entity": "sensor.a", "attribute": "y"}""", """{"type": "entity", "entity": "sensor.gone", "attribute": "x"}""", """{"type": "tile", "entity": "sensor.a"}""")
        val affixed = view("""{"type": "entities", "entities": [{"type": "attribute", "entity": "sensor.a", "attribute": "x", "prefix": "See"}]}""")
        for (v in listOf(card, row, timed, other, affixed)) assertNull(AttributeValues.reason(v, states))
        link = "https://example.org"
        for (v in listOf(card, row, timed, other)) assertNull("a link is drawn", AttributeValues.reason(v, states))
        assertNotNull("but beside a prefix", AttributeValues.reason(affixed, states))
        link = mapOf("a" to 1)
        for (v in listOf(card, row, affixed)) assertNotNull(AttributeValues.reason(v, states))
        for (v in listOf(timed, other)) assertNull(AttributeValues.reason(v, states))
        link = null
        assertNull("nothing is remembered", AttributeValues.reason(card, states))
    }

    /**
     * `.text-content:not(.info)` is hui-generic-entity-row's box: for every domain outside DOMAINS_INPUT_ROW but event, and in a
     * toggle or valve row (`catchInteraction=${!showToggle}`) only while it shows text.
     */
    @Test fun aRowsCardModEmptiesOnlyTheStateBox() {
        fun row(entity: String, css: String = ".text-content:not(.info) { display: none; }") = LovelaceParser.parseCard(JSONObject().put("type", "entities").put("entities", org.json.JSONArray().put(JSONObject().put("entity", entity)
                .put("card_mod", JSONObject().put("style", JSONObject().put("hui-generic-entity-row", JSONObject().put("$", css))))))).entities().single()
        fun mode(entity: String, css: String = ".text-content:not(.info) { display: none; }") = EntityRowSupport.rowMode(row(entity, css))
        fun text(entity: String, state: String) = EntityRowSupport.rowStateDisplay(mode(entity), row(entity), EntityState(entity, state, emptyMap()), 0L, JSONObject()).text
        for (boxed in listOf("sensor.a", "image.a", "climate.a", "timer.a", "update.a")) assertEquals(boxed, RowMode.EMPTY, mode(boxed))
        assertEquals("important too", RowMode.EMPTY, mode("sensor.a", ".text-content:not(.info) { display: none !important }"))
        assertEquals(RowMode.STATIC_TOGGLE, mode("light.a"))
        assertEquals("the toggle isn't in the box", RowMode.STATIC_TOGGLE, mode("siren.a"))
        assertEquals("a vacuum's text is", listOf(RowMode.DYNAMIC_TOGGLE, ""), listOf(mode("vacuum.a"), text("vacuum.a", "docked")))
        assertEquals(listOf(RowMode.VALVE, ""), listOf(mode("valve.a"), text("valve.a", "opening")))
        assertEquals("a group's never", RowMode.GROUP, mode("group.a"))
        assertEquals(RowMode.EVENT, mode("event.a"))
        assertEquals(RowMode.HUMIDIFIER, mode("humidifier.a"))
        assertEquals(RowMode.PLAIN_STATE, mode("sensor.a", ".text-content { display: none }"))
        assertEquals(RowMode.PLAIN_STATE, mode("sensor.a", ".text-content:not(.info) { opacity: 0 }"))
    }
}
