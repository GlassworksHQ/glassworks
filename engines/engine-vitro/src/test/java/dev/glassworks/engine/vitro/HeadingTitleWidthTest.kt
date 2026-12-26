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
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A heading's title is shown whole where there's room for it, however its width falls on the px. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeadingTitleWidthTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("sensor.a", "74", mapOf("friendly_name" to "A", "unit_of_measurement" to "%"))) }
    private val rooms = listOf("Living room", "Kitchen", "Bedroom", "Bathroom", "Office", "Hallway", "Garage", "Garden", "Basement", "Attic", "Laundry", "Dining room", "Kids' room", "Guest room", "Terrace", "Balcony", "Pantry", "Studio", "Workshop", "Entrance")
    private val words = listOf("", " lights", " climate", " & music", " 2", " today", " sensors", " upstairs")

    private fun texts(v: View): List<TextView> = if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList()

    private fun shown(heading: String, vars: Map<String, String>, badges: Boolean, width: Int, style: String = "title"): String {
        val ctx = testContext(activity, store = store, theme = ThemeResolver.resolve(
            ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T",
        ))
        val config = JSONObject().put("type", "heading").put("heading", heading).put("heading_style", style).put("icon", "mdi:sofa")
        if (badges) config.put("badges", org.json.JSONArray().put(JSONObject().put("type", "entity").put("entity", "sensor.a")))
        val v = HeadingCardView(ctx, LovelaceParser.parseCard(config))
        repeat(2) {
            v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        }
        val title = texts(v).first { heading.take(3) in it.text }
        val text = title.layout.text.toString()
        return if (title.layout.getEllipsisCount(0) > 0) "$text (cut)" else text
    }

    @Test fun aTitleWithRoomIsWhole() {
        val cut = sortedMapOf<String, ArrayList<String>>()
        val looks = listOf("a title" to emptyMap(), "a subtitle" to emptyMap(), "a title at 500" to mapOf("ha-heading-card-title-font-weight" to "500"), "a title of 18 px" to mapOf("ha-heading-card-title-font-size" to "18px"))
        for ((look, vars) in looks) for (badges in listOf(true, false)) for (room in rooms) for (word in words) {
            val seen = shown(room + word, vars, badges, 900, if ("subtitle" in look) "subtitle" else "title")
            if ("…" in seen || "(cut)" in seen) cut.getOrPut(look) { ArrayList() } += seen
        }
        assertEquals(cut.mapValues { it.value.size }.toString(), emptyMap<String, List<String>>(), cut)
    }

    @Test fun oneWithoutRoomIsCutAsBefore() {
        val seen = shown("Living room lights upstairs today", emptyMap(), true, 330)
        assertTrue(seen, "…" in seen || "(cut)" in seen)
    }
}
