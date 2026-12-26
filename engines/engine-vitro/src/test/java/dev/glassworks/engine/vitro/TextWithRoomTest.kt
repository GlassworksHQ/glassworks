/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A name or a title is shown whole where there's room for it, however its width falls on the px. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextWithRoomTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val rooms = listOf("Living room", "Kitchen", "Bedroom", "Bathroom", "Office", "Hallway", "Garage", "Garden", "Basement", "Attic", "Laundry", "Dining room", "Kids' room", "Guest room", "Terrace", "Balcony", "Pantry", "Studio", "Workshop", "Entrance")
    private val texts = rooms.flatMap { room -> listOf("", " lights", " climate", " & music", " 2", " today", " sensors", " upstairs").map { room + it } }

    private fun all(v: View): List<TextView> = if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    /** The texts of [texts] that are cut, each in a card of its own, 1,000 px wide. */
    private fun cut(theme: Map<String, String>, cardOf: (Int, String) -> String): List<String> {
        val store = EntityStore()
        for ((i, text) in texts.withIndex()) store.putLocal(EntityState("light.a$i", "on", mapOf("friendly_name" to text)))
        val vv = VitroView(activity, store, Color.BLACK).apply { useTestSession(haBase = "http://homeassistant.local:8123"); holdFirstBuildForStatesMs = 0 }
        vv.setThemes(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(theme + ("a" to "b")))).put("default_theme", "T").put("default_dark_theme", "T")))
        activity.setContentView(vv)
        val cards = JSONArray(texts.mapIndexed { i, t -> JSONObject(cardOf(i, JSONObject.quote(t))).put("grid_options", JSONObject().put("columns", "full")) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("type", "sections").put("max_columns", 1).put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards)))))), null)
        repeat(4) {
            vv.measure(MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(HIGH, MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1000, HIGH)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        }
        val shown = all(vv).filter { v -> v.visibility == View.VISIBLE && v.width > 0 && texts.any { it.startsWith(v.text.toString().trim().take(4).ifEmpty { "-" }) } }
        assertTrue("${shown.size} of ${texts.size} texts, ${all(vv).size} in all", shown.size >= texts.size)
        return shown.filter { it.layout != null && ("\u2026" in it.layout.text || it.layout.getEllipsisCount(0) > 0) }.map { it.layout.text.toString() }
    }

    private companion object {
        /** So high that every card is on the first screen, and built. */
        const val HIGH = 60_000
    }

    @Test fun aTextWithRoomIsWhole() {
        val medium = mapOf("ha-heading-card-title-font-weight" to "500")
        val places = listOf<Triple<String, Map<String, String>, (Int, String) -> String>>(
            Triple("heading", emptyMap()) { _, t -> """{"type":"heading","heading":$t,"icon":"mdi:sofa"}""" },
            Triple("heading at 500", medium) { _, t -> """{"type":"heading","heading":$t,"icon":"mdi:sofa"}""" },
            Triple("subtitle", emptyMap()) { _, t -> """{"type":"heading","heading":$t,"heading_style":"subtitle"}""" },
            Triple("heading's badge", emptyMap()) { i, _ -> """{"type":"heading","heading":"-","badges":[{"type":"entity","entity":"light.a$i","state_content":"name"}]}""" },
            Triple("tile", emptyMap()) { i, _ -> """{"type":"tile","entity":"light.a$i"}""" },
            Triple("button", emptyMap()) { i, _ -> """{"type":"button","entity":"light.a$i","show_name":true}""" },
            Triple("entities row", emptyMap()) { i, _ -> """{"type":"entities","entities":["light.a$i"]}""" },
            Triple("entities title", emptyMap()) { _, t -> """{"type":"entities","title":$t,"entities":["light.a0"]}""" },
            Triple("glance", emptyMap()) { i, _ -> """{"type":"glance","entities":["light.a$i"]}""" },
            Triple("mushroom", emptyMap()) { i, _ -> """{"type":"custom:mushroom-entity-card","entity":"light.a$i"}""" },
            Triple("mushroom chip", emptyMap()) { i, t -> """{"type":"custom:mushroom-chips-card","chips":[{"type":"template","content":$t}]}""" },
            Triple("bubble button", emptyMap()) { i, _ -> """{"type":"custom:bubble-card","card_type":"button","entity":"light.a$i"}""" },
        )
        val off = places.associate { (place, theme, card) -> place to cut(theme, card) }.filterValues { it.isNotEmpty() }
        assertEquals(off.mapValues { it.value.size }.toString(), emptyMap<String, List<String>>(), off)
    }
}
