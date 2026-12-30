/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * `state_content` name parts (`device_name`, `parent_device_name`, `floor_name`, `area_name`) in `<state-display>`
 * ([HaStateDisplay]), on tile cards and heading entity badges (#3372).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StateContentNamePartsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After
    fun resetRegistries() = HaDisplay.reset()

    private fun o() = AndroidJson()

    private fun populateRegistries() {
        HaDisplay.applyFloors(JSONArray()
            .put(o().put("floor_id", "upstairs").put("name", "  Upstairs  "))
            .put(o().put("floor_id", "ground").put("name", "Ground Floor")))
        HaDisplay.applyAreas(JSONArray()
            .put(o().put("area_id", "study").put("name", "Study").put("floor_id", "upstairs"))
            .put(o().put("area_id", "hall").put("name", "Hall").put("floor_id", "ground"))
            .put(o().put("area_id", "attic").put("name", "Attic").put("floor_id", JSONObject.NULL)))
        HaDisplay.applyDevices(JSONArray()
            .put(o().put("id", "hub").put("name", "Raw Hub").put("name_by_user", "  Zigbee Bridge  ").put("area_id", "hall").put("parent_device_id", JSONObject.NULL))
            .put(o().put("id", "lamp").put("name", "Desk Lamp").put("name_by_user", JSONObject.NULL).put("area_id", "study").put("parent_device_id", "hub"))
            .put(o().put("id", "orphan").put("name", "Standalone").put("area_id", "attic").put("parent_device_id", JSONObject.NULL))
            .put(o().put("id", "inherited").put("name", "Child Sensor").put("area_id", JSONObject.NULL).put("parent_device_id", "hub")))
        HaDisplay.applyRegistry(o().put("entities", JSONArray()
            .put(o().put("ei", "light.desk").put("di", "lamp").put("ai", JSONObject.NULL))
            .put(o().put("ei", "sensor.orphan").put("di", "orphan").put("ai", JSONObject.NULL))
            .put(o().put("ei", "sensor.inherited").put("di", "inherited").put("ai", JSONObject.NULL))
            .put(o().put("ei", "sensor.unregistered").put("di", JSONObject.NULL).put("ai", JSONObject.NULL))))
    }

    private fun context(store: EntityStore, version: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { 1_794_499_680_000L },
        haConfig = { JSONObject().put("version", version) },
    )

    private fun View.texts(): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(this)
        return out
    }

    private fun mount(view: View) {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(800, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, 800, view.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun stateDisplayResolvesDeviceParentDeviceAndFloorNames() {
        populateRegistries()
        val desk = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))
        val inherited = EntityState("sensor.inherited", "21", mapOf("friendly_name" to "Temp"))
        val orphan = EntityState("sensor.orphan", "ok", mapOf("friendly_name" to "Orphan"))
        val bare = EntityState("sensor.unregistered", "42", mapOf("friendly_name" to "Bare"))

        assertEquals("Desk Lamp", HaStateDisplay.of(desk, listOf("device_name"), 0L, JSONObject()).text)
        assertEquals("Zigbee Bridge", HaStateDisplay.of(desk, listOf("parent_device_name"), 0L, JSONObject()).text)
        assertEquals("Upstairs", HaStateDisplay.of(desk, listOf("floor_name"), 0L, JSONObject()).text)
        assertEquals(
            "On · Desk Lamp · Zigbee Bridge · Upstairs",
            HaStateDisplay.of(desk, listOf("state", "device_name", "parent_device_name", "floor_name"), 0L, JSONObject()).text,
        )
        // Floor comes from the entity's effective area (here inherited from parent device -> Hall -> Ground Floor).
        assertEquals("Ground Floor", HaStateDisplay.of(inherited, listOf("floor_name"), 0L, JSONObject()).text)
        // Missing parent device or floor falls back to formatted entity state when no part resolves.
        assertEquals("Ok", HaStateDisplay.of(orphan, listOf("parent_device_name"), 0L, JSONObject()).text)
        assertEquals("Ok", HaStateDisplay.of(orphan, listOf("floor_name"), 0L, JSONObject()).text)
        assertEquals("42", HaStateDisplay.of(bare, listOf("device_name"), 0L, JSONObject()).text)
        // Missing parts alongside a non-empty part are omitted cleanly.
        assertEquals("Ok · Standalone", HaStateDisplay.of(orphan, listOf("state", "device_name", "parent_device_name", "floor_name"), 0L, JSONObject()).text)
    }

    @Test
    fun tileCardShowsNamePartsAndUpdatesWhenRegistriesArrive() {
        // Since 2027.1 the names beside each other read as one.
        for ((version, line) in listOf("2026.12.0" to "On · Desk Lamp · Zigbee Bridge · Upstairs", "2027.1.0" to "On · Desk Lamp Zigbee Bridge Upstairs")) {
            HaDisplay.reset()
            tileFollowsTheRegistries(version, line)
        }
    }

    private fun tileFollowsTheRegistries(version: String, line: String) {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        }
        val raw = JSONObject("""{"type":"tile","entity":"light.desk","state_content":["state","device_name","parent_device_name","floor_name"]}""")
        val view = TileCardView(context(store, version), CardConfig("tile", raw))
        mount(view)
        // Before registries arrive, only state resolves.
        assertTrue(view.texts().toString(), "On" in view.texts())

        // Once registries load, store.renotifyAll() refreshes the tile state line.
        populateRegistries()
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertTrue("$version ${view.texts()}", line in view.texts())
    }

    @Test
    fun headingEntityBadgesShowDeviceParentDeviceAndFloorNames() {
        populateRegistries()
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        }
        val raw = JSONObject(
            """
            {
              "type": "heading",
              "heading": "Office",
              "badges": [
                {"type": "entity", "entity": "light.desk", "state_content": "device_name"},
                {"type": "entity", "entity": "light.desk", "state_content": "parent_device_name"},
                {"type": "entity", "entity": "light.desk", "state_content": "floor_name"}
              ]
            }
            """.trimIndent(),
        )
        val view = HeadingCardView(context(store), CardConfig("heading", raw))
        mount(view)
        val texts = view.texts()
        assertTrue(texts.toString(), "Desk Lamp" in texts)
        assertTrue(texts.toString(), "Zigbee Bridge" in texts)
        assertTrue(texts.toString(), "Upstairs" in texts)
    }
}
