/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A name or a title is shown whole where there's room for it, however its width falls on the px. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextWithRoomTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val rooms = listOf("Living room", "Kitchen", "Bedroom", "Bathroom", "Office", "Hallway", "Garage", "Garden", "Basement", "Attic", "Laundry", "Dining room", "Kids' room", "Guest room", "Terrace", "Balcony", "Pantry", "Studio", "Workshop", "Entrance")
    private val texts = rooms.flatMap { room -> listOf("", " lights", " climate", " & music", " 2", " today", " sensors", " upstairs").map { room + it } }

    private val store = EntityStore().apply { for ((i, text) in texts.withIndex()) putLocal(EntityState("light.a$i", "on", mapOf("friendly_name" to text))) }

    private fun all(v: View): List<TextView> = if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    /** The texts of [texts] that are cut, each in a card of its own, 667 CSS px wide. */
    private fun cut(theme: Map<String, String>, make: (VitroCardContext, CardConfig) -> View, json: (Int, String) -> String): List<String> {
        val ctx = testContext(activity, store = store, theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(theme + ("a" to "b")))).put("default_theme", "T")), true, "T"))
        val width = (667 * activity.resources.displayMetrics.density).toInt()
        return texts.mapIndexedNotNull { i, text ->
            val card = make(ctx, LovelaceParser.parseCard(JSONObject(json(i, JSONObject.quote(text)))))
            repeat(2) {
                card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            val shown = all(card).filter { it.isShownIn(card) && it.text.toString().trim() == text }
            // A card that draws the name itself has no such text.
            if (shown.isEmpty()) return listOf("no text view for $text")
            shown.map { it.layout.text.toString() to it.layout.getEllipsisCount(0) }.firstOrNull { (seen, dots) -> "\u2026" in seen || dots > 0 }?.first
        }
    }

    private fun View.isShownIn(card: View): Boolean = generateSequence(this) { it.parent as? View }.takeWhile { it !== card }.all { it.visibility == View.VISIBLE } && width > 0

    private class Place(val name: String, val make: (VitroCardContext, CardConfig) -> View, val theme: Map<String, String> = emptyMap(), val json: (Int, String) -> String)

    /** Which texts fall on the edge depends on the px: the S1's, the NSPanel Pro 120's, a panel's at 1.5 and a phone's. */
    @Test @Config(qualifiers = "mdpi") fun aTextWithRoomIsWholeAt1() = everyTextIsWhole(1f)
    @Test @Config(qualifiers = "213dpi") fun aTextWithRoomIsWholeAt1331() = everyTextIsWhole(1.33125f)
    @Test fun aTextWithRoomIsWholeAt15() = everyTextIsWhole(1.5f)
    @Test @Config(qualifiers = "420dpi") fun aTextWithRoomIsWholeAt2625() = everyTextIsWhole(2.625f)

    private fun everyTextIsWhole(density: Float) {
        assertEquals(density, activity.resources.displayMetrics.density, 0.001f)
        val heading = { c: VitroCardContext, config: CardConfig -> HeadingCardView(c, config) }
        val places = listOf(
            Place("heading", heading) { _, t -> """{"type":"heading","heading":$t,"icon":"mdi:sofa"}""" },
            Place("heading at 500", heading, mapOf("ha-heading-card-title-font-weight" to "500")) { _, t -> """{"type":"heading","heading":$t,"icon":"mdi:sofa"}""" },
            Place("subtitle", heading) { _, t -> """{"type":"heading","heading":$t,"heading_style":"subtitle"}""" },
            Place("heading's badge", heading) { i, _ -> """{"type":"heading","heading":"-","badges":[{"type":"entity","entity":"light.a$i","state_content":"name"}]}""" },
            Place("tile", { c, config -> TileCardView(c, config) }) { i, _ -> """{"type":"tile","entity":"light.a$i"}""" },
            Place("button", { c, config -> ButtonCardView(c, config) }) { i, _ -> """{"type":"button","entity":"light.a$i","show_name":true}""" },
            Place("entities title", { c, config -> EntitiesCardView(c, config) }) { _, t -> """{"type":"entities","title":$t,"entities":[]}""" },
            Place("glance", { c, config -> GlanceCardView(c, config) }) { i, _ -> """{"type":"glance","entities":["light.a$i"]}""" },
            Place("entity", { c, config -> EntityCardView(c, config) }) { i, _ -> """{"type":"entity","entity":"light.a$i"}""" },
            Place("mushroom chip", { c, config -> MushroomChipsCardView(c, config) }) { _, t -> """{"type":"custom:mushroom-chips-card","chips":[{"type":"template","content":$t}]}""" },
        )
        val off = places.associate { it.name to cut(it.theme, it.make, it.json) }.filterValues { it.isNotEmpty() }
        assertEquals(off.mapValues { it.value.size }.toString(), emptyMap<String, List<String>>(), off)
    }
}
