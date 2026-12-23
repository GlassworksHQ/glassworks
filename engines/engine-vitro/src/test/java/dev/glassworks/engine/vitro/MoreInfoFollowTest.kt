/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * What a More Info dialog asks Home Assistant for beside the dashboard's entities, and that it ends with the dialog: a
 * group's members (#3701), a vacuum's battery (#3702) and its own entity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-port-mdpi")
class MoreInfoFollowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /** Each follow asked for, in order, and the ones still open. */
    private val asked = ArrayList<Set<String>>()
    private val open = ArrayList<Set<String>>()
    private val ws = ArrayList<JSONObject>()
    private var entries = JSONObject()
    private var refuse = false

    @After fun tearDown() = HaDisplay.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun idle() = ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)

    private fun sheet(id: String, parents: List<String> = emptyList()): MoreInfoSheet {
        val session = VitroSession(
            haBase = FakeHaServer.BASE, store = store, accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            callWs = { msg, done -> ws += msg; if (msg.optString("type") == "config/entity_registry/get_entries") done(!refuse, entries.takeIf { !refuse }, null) else done(false, null, null) },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            followWhile = { ids -> asked += ids; open += ids; { open.remove(ids) } },
        )
        val sheet = MoreInfoSheet(VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), true), ViewBuildTag(emptyList())))) {}
        activity.setContentView(sheet)
        sheet.parents = parents
        sheet.show(id)
        idle()
        return sheet
    }

    private fun close(sheet: MoreInfoSheet) {
        sheet.dismiss()
        idle()
        assertEquals("nothing is followed once it's closed", emptyList<Set<String>>(), open)
    }

    private fun light(id: String, vararg attrs: Pair<String, Any?>) = EntityState(id, "on", mapOf("friendly_name" to id, "supported_color_modes" to listOf("brightness"), "brightness" to 128) + attrs)

    @Test fun aGroupAsksForAllItsMembersAtOnceAndDrawsThemAsTheyCome() {
        val members = (1..300).map { "light.m$it" }
        store.putLocal(light("light.group", "entity_id" to members))
        val s = sheet("light.group")
        assertEquals("one for the members, one for the group", 2, asked.size)
        assertEquals(setOf(setOf("light.group"), members.toSet()), asked.toSet())
        fun tiles() = all(s).filterIsInstance<TileCardView>().map { it.config.raw.getString("entity") }
        assertEquals(emptyList<String>(), tiles())
        // One of them is a group itself: a tile, and its own members aren't asked for.
        store.putLocal(light("light.m1", "entity_id" to listOf("light.deep")))
        store.putLocal(light("light.m2"))
        idle()
        assertEquals(listOf("light.m1", "light.m2"), tiles())
        // The group changes: the new list is followed, and the old one no more.
        store.putLocal(light("light.group", "entity_id" to listOf("light.m2", "light.new")))
        idle()
        assertEquals(setOf("light.m2", "light.new"), asked.last())
        assertEquals(setOf(setOf("light.group"), setOf("light.m2", "light.new")), open.toSet())
        assertEquals(2, open.size)
        close(s)
    }

    @Test fun aVacuumAsksWhichOfItsSensorsAreBatteriesAndFollowsThose() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei":"vacuum.robot","pl":"x","di":"d"},{"ei":"binary_sensor.robot_low","pl":"x","di":"d"},
            {"ei":"sensor.robot_battery","pl":"x","di":"d"},{"ei":"binary_sensor.robot_charging","pl":"x","di":"d"},{"ei":"sensor.robot_area","pl":"x","di":"d"},
            {"ei":"button.robot","pl":"x","di":"d"},{"ei":"sensor.other","pl":"x","di":"e"}]""")))
        entries = JSONObject("""{"binary_sensor.robot_low":{"device_class":null,"original_device_class":"battery"},"sensor.robot_battery":{"device_class":"battery","original_device_class":null},
            "binary_sensor.robot_charging":{"device_class":null,"original_device_class":"battery_charging"},"sensor.robot_area":{"device_class":"battery_x","original_device_class":"area"}}""")
        store.putLocal(EntityState("vacuum.robot", "docked", mapOf("supported_features" to 8192)))
        val s = sheet("vacuum.robot")
        val get = ws.single { it.optString("type") == "config/entity_registry/get_entries" }.getJSONArray("entity_ids")
        assertEquals(setOf("binary_sensor.robot_low", "sensor.robot_battery", "binary_sensor.robot_charging", "sensor.robot_area"), (0 until get.length()).map { get.getString(it) }.toSet())
        assertEquals(listOf(setOf("vacuum.robot"), setOf("binary_sensor.robot_low", "sensor.robot_battery", "binary_sensor.robot_charging")), asked)
        assertFalse("80%" in texts(s))
        store.putLocal(EntityState("binary_sensor.robot_low", "off", mapOf("device_class" to "battery")))
        store.putLocal(EntityState("sensor.robot_battery", "80", mapOf("device_class" to "battery")))
        idle()
        assertTrue("the sensor before the binary one", "80%" in texts(s))
        close(s)
    }

    @Test fun aVacuumsBatteryIsAskedForAgainAfterAFailure() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei":"vacuum.robot","pl":"x","di":"d"},{"ei":"sensor.robot_battery","pl":"x","di":"d"}]""")))
        entries = JSONObject("""{"sensor.robot_battery":{"device_class":"battery","original_device_class":null}}""")
        refuse = true
        store.putLocal(EntityState("vacuum.robot", "docked", mapOf("supported_features" to 8192)))
        val s = sheet("vacuum.robot")
        assertEquals(listOf(setOf("vacuum.robot")), asked)
        refuse = false
        store.putLocal(EntityState("vacuum.robot", "cleaning", mapOf("supported_features" to 8192)))
        idle()
        assertEquals(setOf("sensor.robot_battery"), asked.last())
        close(s)
    }

    @Test fun aVacuumsBatteryStaysThroughItsHistory() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei":"vacuum.robot","pl":"x","di":"d"},{"ei":"sensor.robot_battery","pl":"x","di":"d"}]""")))
        entries = JSONObject("""{"sensor.robot_battery":{"device_class":"battery","original_device_class":null}}""")
        store.putLocal(EntityState("vacuum.robot", "docked", mapOf("supported_features" to 8192)))
        val s = sheet("vacuum.robot")
        store.putLocal(EntityState("sensor.robot_battery", "80", mapOf("device_class" to "battery")))
        idle()
        assertTrue("80%" in texts(s))
        fun press(label: String) = all(s).single { it.isShown && it.isClickable && it.contentDescription == label }.performClick().also { idle() }
        press(dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.history"))
        assertEquals("in its History", setOf(setOf("vacuum.robot"), setOf("sensor.robot_battery")), open.toSet())
        // A new level while it's hidden, and one after.
        store.putLocal(EntityState("sensor.robot_battery", "79", mapOf("device_class" to "battery")))
        press(dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.back_to_info"))
        assertTrue("79%" in texts(s))
        store.putLocal(EntityState("sensor.robot_battery", "78", mapOf("device_class" to "battery")))
        idle()
        assertTrue("78%" in texts(s))
        assertEquals("looked for once", 1, ws.count { it.optString("type") == "config/entity_registry/get_entries" })
        assertEquals(2, asked.size)
        close(s)
    }

    @Test fun aGroupsMembersStayFollowedInItsHistoryAndInAMembersDialog() {
        store.putLocal(light("light.group", "entity_id" to listOf("light.m1", "light.m2")))
        val s = sheet("light.group")
        val whole = setOf(setOf("light.group"), setOf("light.m1", "light.m2"))
        assertEquals(whole, open.toSet())
        fun press(label: String) = all(s).single { it.isShown && it.isClickable && it.contentDescription == label }.performClick().also { idle() }
        press(dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.history"))
        assertEquals("in its History", whole, open.toSet())
        press(dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.back_to_info"))
        assertEquals("asked for once", 2, asked.size)
        close(s)
        store.putLocal(light("light.m1"))
        val member = sheet("light.m1", parents = listOf("light.group"))
        assertEquals(listOf(setOf("light.m1", "light.group", "light.m2")), open)
        close(member)
    }

    @Test fun anotherEntityInTheSameDialogReplacesTheFirst() {
        store.putLocal(light("light.a"))
        store.putLocal(light("light.b"))
        val s = sheet("light.a")
        close(s)
        val next = sheet("light.b")
        assertEquals(listOf(setOf("light.b")), open)
        close(next)
    }
}
