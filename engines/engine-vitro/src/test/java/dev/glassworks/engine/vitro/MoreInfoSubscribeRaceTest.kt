/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CoverActionButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.cards.VerticalTogglePillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * More Info's sheet and a state that lands while it opens (#1701): between the sheet reading the entity's state and
 * following it, a state that arrives or changes was never seen. The sheet stayed on what it read: "Unknown" and no
 * controls for an entity whose cards showed its state (CI's device runs: a timer, a garage door, a device tracker).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoSubscribeRaceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", "2026.12.0") },
        callService = { _, _, _, _ -> }, callWs = { _, done -> done(true, JSONObject(), null) },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("is_admin", true) },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun garage(state: String) = EntityState("cover.garage_door", state, mapOf("supported_features" to 3, "device_class" to "garage", "friendly_name" to "Garage Door"))

    /** The sheet opened for [id], [during] run once it has read the state and built its body, then the main looper idled. */
    private fun open(id: String, during: () -> Unit): MoreInfoSheet {
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.afterBuildForTests = during
        activity.setContentView(sheet)
        sheet.show(id)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    @Test
    fun aStateThatArrivesWhileTheSheetOpensIsShown() {
        val sheet = open("cover.garage_door") { store.putLocal(garage("closed")) }
        assertTrue(sheet.texts().toString(), "Closed" in sheet.texts())
        assertFalse(sheet.texts().toString(), "Unknown" in sheet.texts())
        assertTrue("the door's controls", all(sheet).filterIsInstance<CoverActionButton>().isNotEmpty())
    }

    @Test
    fun aStateThatChangesWhileTheSheetOpensIsTheOneShown() {
        store.putLocal(garage("open"))
        val sheet = open("cover.garage_door") { store.putLocal(garage("closed")) }
        // The state header says the new state ("Open" is also the door's button).
        assertTrue(sheet.texts().toString(), "Closed" in sheet.texts())
    }

    @Test
    fun aTimerWhoseStateArrivesWhileItsSheetOpensShowsItsTime() {
        val sheet = open("timer.roast") {
            store.putLocal(EntityState("timer.roast", "idle", mapOf("duration" to "0:10:00", "editable" to true, "friendly_name" to "Roast")))
        }
        assertFalse(sheet.texts().toString(), "Unknown" in sheet.texts())
        // Its state, its duration in the fields and its Start: CI's showed "Unknown", empty fields and no button.
        assertTrue(sheet.texts().toString(), "Idle" in sheet.texts() && "10" in sheet.texts() && "Start" in sheet.texts())
    }

    @Test
    fun aColourLightWhoseStateArrivesWhileTheSheetOpensGetsItsControls() {
        val colourLight = EntityState(
            "light.desk",
            "on",
            mapOf(
                "friendly_name" to "Desk",
                "brightness" to 128,
                "color_mode" to "rgb",
                "supported_color_modes" to listOf("rgb"),
                "rgb_color" to listOf(255, 120, 0),
            ),
        )
        val sheet = open("light.desk") { store.putLocal(colourLight) }
        assertTrue("the brightness slider", all(sheet).any { it is VerticalSliderPillView })
        assertTrue("the colour wheel", all(sheet).any { it is RgbColorWheelView })
        assertTrue("no plain toggle left from the stateless open", all(sheet).none { it is VerticalTogglePillView })
    }
}
