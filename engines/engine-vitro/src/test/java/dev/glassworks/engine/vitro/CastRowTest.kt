/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.cards.FractionalHeight
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * `hui-cast-row` in an entities card (#4049): what HA's page shows in a browser that can't cast, as the panel's can't.
 * Native graphics: how the name and the text share a narrow row needs real text widths.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CastRowTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun card(vararg rows: String, base: String = "https://homeassistant.local", width: Int = 500): EntitiesCardView {
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [${rows.joinToString()}]}"""))
        val v = EntitiesCardView(testContext(activity, session = testSession(haBase = base)), config)
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown || it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun text(v: View, s: String) = all(v).filterIsInstance<TextView>().single { it.text.toString() == s }
    private fun left(v: View, card: View): Int = if (v === card) 0 else v.left + left(v.parent as View, card)
    private fun top(v: View, card: View): Int = if (v === card) 0 else v.top + top(v.parent as View, card)

    @Test fun aCastRowSaysThePanelCantCast() {
        val c = card("""{"type": "cast", "view": "tv"}""", """{"type": "cast", "view": "tv", "name": "Kitchen", "icon": "mdi:cast"}""")
        assertEquals(listOf("Home Assistant Cast", "Cast API unavailable", "Kitchen", "Cast API unavailable"), texts(c))
        assertEquals(listOf("mdi:television", "mdi:cast"), all(c).filterIsInstance<MdiIconView>().map { it.icon })
        assertTrue("nothing to tap", all(c).none { it.isClickable && it !== c })
    }

    @Test fun aPageOverPlainHttpSaysThatFirstButNotOnLocalhost() {
        assertEquals("Cast requires HTTPS", SpecialRows.castMessage("http://homeassistant.local:8123"))
        assertEquals("Cast requires HTTPS", SpecialRows.castMessage("http://192.0.2.10:8123"))
        assertEquals("Cast API unavailable", SpecialRows.castMessage("https://homeassistant.local:8123"))
        assertEquals("Cast API unavailable", SpecialRows.castMessage("http://localhost:8123"))
        assertEquals(listOf("Home Assistant Cast", "Cast requires HTTPS"), texts(card("""{"type": "cast"}""", base = "http://homeassistant.local:8123")))
    }

    @Test fun aHiddenCastRowKeepsItsGap() {
        val a = """{"type": "text", "name": "One", "text": "1"}"""
        val b = """{"type": "text", "name": "Two", "text": "2"}"""
        fun apart(c: View) = top(text(c, "Two"), c) - top(text(c, "One"), c)
        val hidden = card(a, """{"type": "cast", "hide_if_unavailable": true}""", b)
        assertEquals(listOf("One", "1", "Two", "2"), texts(hidden))
        assertEquals(8, apart(hidden) - apart(card(a, b)))
        // JavaScript's truthiness: 0 and "" don't hide it.
        assertEquals(2, texts(card("""{"type": "cast", "hide_if_unavailable": 0}""")).size)
        assertEquals(2, texts(card("""{"type": "cast", "hide_if_unavailable": ""}""")).size)
    }

    @Test fun anEmptyNameOrIconReplacesTheDefault() {
        assertEquals(listOf("", "Cast API unavailable"), texts(card("""{"type": "cast", "name": null}""")))
        val c = card("""{"type": "cast", "icon": ""}""")
        assertEquals(0, all(c).filterIsInstance<MdiIconView>().single().width)
    }

    @Test fun onANarrowRowTheTextWrapsAndTheNameIsCut() {
        val wide = card("""{"type": "cast"}""", width = 500)
        assertEquals(1, text(wide, "Cast API unavailable").lineCount)
        val narrow = card("""{"type": "cast"}""", width = 300)
        val why = text(narrow, "Cast API unavailable")
        assertEquals(2, why.lineCount)
        assertEquals("16 px inside the card's border", 300 - 1 - 16, left(why, narrow) + why.width)
        val name = text(narrow, "Home Assistant Cast")
        assertTrue("the name keeps its share", name.width in 60..130)
        assertTrue(name.right <= why.left)
        // Two lines of 22.4 px, unrounded, as the card stacks its rows; one is the icon's box.
        assertEquals(44.8f, (why.parent as FractionalHeight).fractionalHeight(), 0.05f)
        assertEquals(22.4f, (text(card("""{"type": "cast", "icon": null}"""), "Cast API unavailable").parent as FractionalHeight).fractionalHeight(), 0.05f)
    }

    @Test fun onAVeryNarrowRowNameAndTextRunPastItsEnd() {
        // GeckoView, 150 px: `.flex` can't be narrower than the whole name and the text's longest word.
        val c = card("""{"type": "cast"}""", width = 150)
        val name = text(c, "Home Assistant Cast")
        val why = text(c, "Cast API unavailable")
        val row = why.parent as ViewGroup
        assertTrue("the text starts past the card", left(why, c) > 150)
        assertTrue("the name isn't squeezed to nothing", name.width > 100)
        assertTrue("cut 16 px in", row.clipToPadding && row.paddingRight == 16)
    }

    @Test fun onARightToLeftPageTheIconIsAtTheRightAndTheTextAtTheLeft() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val c = card("""{"type": "cast"}""", width = 500)
            val icon = all(c).filterIsInstance<MdiIconView>().single()
            val name = text(c, "Home Assistant Cast")
            val why = text(c, "Cast API unavailable")
            assertEquals("8 px in from the row's start, 16 px inside the border", 500 - 1 - 16 - 8, left(icon, c) + icon.width)
            assertEquals("the name 24 px after the icon", left(icon, c) - 24, left(name, c) + name.width)
            assertEquals("the text ends at the other side", 1 + 16, left(why, c))
            // Wrapped, its lines start at the right.
            val narrow = text(card("""{"type": "cast"}""", width = 300), "Cast API unavailable")
            assertEquals(2, narrow.lineCount)
            assertEquals(narrow.width.toFloat(), narrow.layout.getLineRight(1), 1f)
        } finally {
            HaLocale.reset()
        }
    }
}
