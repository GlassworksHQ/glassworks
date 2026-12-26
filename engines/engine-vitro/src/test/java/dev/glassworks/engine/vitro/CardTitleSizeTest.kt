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
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.titleSize
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A card's title in the size and color a theme gives it (#4480: `--ha-card-header-font-size`, `--ha-card-header-color`), and what's under it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardTitleSizeTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }

    private fun context(vars: Map<String, String>) = testContext(
        activity, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T"),
    )

    @Test fun theSizeAsHomeAssistantReadsIt() {
        fun size(vararg vars: Pair<String, String>) = context(mapOf(*vars)).titleSize()
        assertEquals(24f, size(), 0f)
        assertEquals(15f, size("ha-card-header-font-size" to "15px"), 0.001f)
        assertEquals("a rem is Home Assistant's 14 px", 17.5f, size("ha-card-header-font-size" to "1.25rem"), 0.001f)
        assertEquals(25f, size("ha-font-size-2xl" to "25px"), 0.001f)
        assertEquals("the header's own first", 15f, size("ha-card-header-font-size" to "15px", "ha-font-size-2xl" to "25px"), 0.001f)
        assertEquals(20f, size("ha-card-header-font-size" to "var(--big)", "big" to "20px"), 0.001f)
        for (not in listOf("", "banana", "17", "inherit")) assertEquals("\"$not\"", 24f, size("ha-card-header-font-size" to not), 0f)
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun card(type: String, vars: Map<String, String>): View {
        val ctx = context(vars)
        val config = LovelaceParser.parseCard(JSONObject(when (type) {
            "entities" -> """{"type":"entities","title":"Living","entities":["light.a"]}"""
            "glance" -> """{"type":"glance","title":"Living","entities":["light.a"]}"""
            else -> """{"type":"markdown","title":"Living","content":"Bins"}"""
        }))
        val v = when (type) { "entities" -> EntitiesCardView(ctx, config); "glance" -> GlanceCardView(ctx, config); else -> MarkdownCardView(ctx, config) }
        v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    @Test fun theCardIsAsTallAsItsTitleMakesIt() {
        for (type in listOf("entities", "glance", "markdown")) {
            val plain = card(type, emptyMap())
            assertEquals(type, 24f, views(plain).filterIsInstance<TextView>().first { "Living" in it.text }.textSize, 0.001f)
            for (size in listOf(14f, 18f, 34f)) {
                val set = card(type, mapOf("ha-card-header-font-size" to "${size}px", "ha-card-header-color" to "#123456"))
                val title = views(set).filterIsInstance<TextView>().first { "Living" in it.text }
                assertEquals("$type at $size", size, title.textSize, 0.001f)
                assertEquals("$type at $size", 0xFF123456.toInt(), title.currentTextColor)
                // One line of 1.2 times the size; the padding round it stays.
                assertEquals("$type at $size", 1.2f * (size - 24f), (set.height - plain.height).toFloat(), 1f)
            }
        }
    }
}
