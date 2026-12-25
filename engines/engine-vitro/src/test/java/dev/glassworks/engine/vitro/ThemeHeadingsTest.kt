/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What a theme sets for headings and for the bar on picture cards, with the numbers of Home Assistant 2026.12's page (#3878). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ThemeHeadingsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
    }

    private fun context(vars: Map<String, String>) = testContext(
        activity, store, theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T"),
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun text(v: View, said: String) = all(v).filterIsInstance<TextView>().single { it.text.toString() == said }

    private fun heading(style: String, vars: Map<String, String>) =
        HeadingCardView(context(vars), LovelaceParser.parseCard(JSONObject().put("type", "heading").put("heading", "Hall").put("heading_style", style)))

    /** The card's height, its text's size, weight and color. */
    private fun check(style: String, vars: Map<String, String>, height: Float, size: Float, weight: Int, color: Int? = null) {
        val card = heading(style, vars.mapKeys { "ha-heading-card-$style-${it.key}" })
        val t = text(card, "Hall")
        assertEquals("$vars: height", height, card.exactHeightPx, 0.05f)
        assertEquals("$vars: size", size, t.textSize, 0.01f)
        assertSame("$vars: weight", VitroFonts.typeface(activity, weight, size), t.typeface)
        if (color != null) assertEquals("$vars: color", color, t.currentTextColor)
    }

    @Test
    fun aTitleHasTheThemesWeightAndLine() {
        check("title", emptyMap(), 25.6f, 16f, 400)
        check("title", mapOf("font-weight" to "700", "line-height" to "2"), 32f, 16f, 700)
        check("title", mapOf("font-weight" to "bold", "line-height" to "20px"), 24f, 16f, 700)
        check("title", mapOf("font-size" to "32px", "line-height" to "1"), 32f, 32f, 400)
        check("title", mapOf("font-weight" to "banana", "line-height" to "banana"), 25.6f, 16f, 400)
    }

    @Test
    fun aSubtitleHasItsOwn() {
        check("subtitle", emptyMap(), 24f, 14f, 500)
        check("subtitle", mapOf("color" to "#ff0000", "font-size" to "18px", "font-weight" to "300", "line-height" to "1.5"), 27f, 18f, 300, Color.RED)
        check("subtitle", mapOf("font-size" to "1.5em", "line-height" to "40px"), 40f, 21f, 500)
        check("subtitle", mapOf("font-size" to "30px"), 36f, 30f, 500)
        check("subtitle", mapOf("line-height" to "300%", "font-size" to "banana"), 42f, 14f, 500)
        val title = heading("subtitle", mapOf("ha-heading-card-title-color" to "#ff0000", "ha-heading-card-title-line-height" to "4"))
        assertEquals("a title's are not a subtitle's", 24f, title.exactHeightPx, 0.05f)
    }

    private fun picture(json: String, vars: Map<String, String>) = PictureCardView(context(vars), LovelaceParser.parseCard(JSONObject(json))).also {
        activity.setContentView(it)
        ShadowLooper.idleMainLooper()
    }

    /** The color behind [v], from the nearest view round it that has one. */
    private fun behind(v: View): Int = generateSequence(v.parent as? View) { it.parent as? View }.firstNotNullOf { (it.background as? ColorDrawable)?.color }

    @Test
    fun aPictureCardsBarHasTheThemesColors() {
        val own = mapOf("ha-picture-card-background-color" to "rgba(255, 0, 0, 0.5)", "ha-picture-card-text-color" to "yellow")
        val entity = """{"type":"picture-entity","entity":"light.a","image":"/local/a.png","name":"Pic"}"""
        val glance = """{"type":"picture-glance","title":"Pic","image":"/local/a.png","entities":["light.a"]}"""
        for (json in listOf(entity, glance)) {
            text(picture(json, emptyMap()), "Pic").let { t ->
                assertEquals("$json: Home Assistant's text", Color.WHITE, t.currentTextColor)
                assertEquals("$json: Home Assistant's bar", 0x4D000000, behind(t))
            }
            text(picture(json, own), "Pic").let { t ->
                assertEquals(json, Color.YELLOW, t.currentTextColor)
                assertEquals(json, 0x80FF0000.toInt(), behind(t))
            }
        }
        val clear = text(picture(entity, mapOf("ha-picture-card-background-color" to "transparent")), "Pic")
        assertEquals("no bar", Color.TRANSPARENT, behind(clear))
    }
}
