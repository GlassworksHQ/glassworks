/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.BubbleMenu
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What JSON holds, to compare. */
internal fun JSONObject.plain(): Map<String, Any?> = keys().asSequence().associateWith { get(it).let { v -> if (v is JSONArray) v.plain() else v } }
internal fun JSONArray.plain(): List<Any?> = List(length()) { get(it) }

/** The menu of a Bubble Card sub-button (#3544) against Bubble 3.4.3's own helpers.js and lists.js, run in Node over the same entities. */
class BubbleMenuModelTest {
    private fun raw(attribute: String?) = JSONObject().apply { attribute?.let { put("select_attribute", it) } }

    @Test fun itsOptionsAndCommandsAreBubbles() {
        val rows = JSONArray(javaClass.getResource("/dev/glassworks/engine/vitro/bubble-menus.json")!!.readText())
        var menus = 0
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val id = r.getString("id")
            val attribute = r.opt("attribute") as? String
            val what = "$id $attribute"
            val a = r.getJSONObject("attributes")
            val s = EntityState(id, r.getString("state"), a.keys().asSequence().associateWith { k -> a.get(k).let { v -> if (v is JSONArray) v.plain() else v.takeUnless { it == JSONObject.NULL } } })
            val menu = BubbleMenu.of(raw(attribute), id)
            // Bubble has no command for these, or reads a select's options by an attribute it doesn't have.
            if (id == "sensor.a" || id.contains("select.") && attribute != null) { assertNull(what, menu); continue }
            menus++
            val options = r.getJSONArray("options").plain()
            assertEquals(what, options, menu!!.options(s))
            assertEquals(what, r.opt("selected") as? String, menu.selected(s))
            if (options.isEmpty()) continue
            val call = menu.call(options.last() as String)
            val theirs = r.getJSONArray("calls").getJSONArray(0)
            assertEquals("one command: $what", 1, r.getJSONArray("calls").length())
            assertEquals(what, theirs.getString(0), call.domain + "." + call.service)
            assertEquals(what, theirs.getJSONObject(1).plain(), call.data.plain())
            assertEquals("icon of $what", r.opt("icon") as? String, if (menu.isHvac) "mdi:power" else menu.iconOf)
            assertEquals("name of $what", r.getString("named"), menu.nameOf ?: "state")
        }
        assertTrue("$menus menus", menus >= 16)
    }

    /** The site's checker and the skill's read them from there. */
    @Test fun theDeclarationHasEveryList() {
        val declared = NativeOptions.schema.getJSONObject("bubbleMenus").plain()
        assertEquals(BubbleMenu.LISTS, declared)
    }

    @Test fun anUnavailableEntityHasNoOptions() {
        val menu = BubbleMenu.of(raw(null), "select.a")!!
        assertEquals(emptyList<String>(), menu.options(EntityState("select.a", "unavailable", mapOf("options" to listOf("a")))))
        assertEquals("nor one that is gone", emptyList<String>(), menu.options(null))
    }

    /** `getSubButtonOptions`: an explicit type wins over what the entity is. */
    @Test fun whichSubButtonsAreMenus() {
        fun menu(json: String, entity: String?) = BubbleMenu.isMenu(JSONObject(json), entity)
        assertTrue(menu("{}", "input_select.a"))
        assertTrue(menu("""{"select_attribute": "effect_list"}""", "light.a"))
        assertTrue(menu("""{"sub_button_type": "select"}""", "light.a"))
        assertFalse(menu("""{"sub_button_type": "default"}""", "select.a"))
        assertFalse(menu("{}", "light.a"))
        assertFalse(menu("""{"select_attribute": ""}""", "light.a"))
        assertNull("no list to show", BubbleMenu.of(JSONObject("""{"sub_button_type": "select"}"""), "light.a"))
        assertNull("never a plain select command", BubbleMenu.of(raw("alarm_modes"), "alarm_control_panel.a"))
        assertTrue(BubbleMenu.isAlarm(raw("alarm_modes"), "alarm_control_panel.a"))
        assertFalse(BubbleMenu.isAlarm(raw("alarm_modes"), "light.a"))
        assertFalse(BubbleMenu.isAlarm(raw("alarm_modes").put("sub_button_type", "default"), "alarm_control_panel.a"))
    }
}
