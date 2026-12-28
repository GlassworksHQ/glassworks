/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.MoreInfoBody
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.MoreInfoMembersView
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Opening an entity outside the page starts its subscription after the sheet has mounted its controls (#4888). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoFirstStateTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val main get() = shadowOf(Looper.getMainLooper())
    private val limits = mapOf("min_temp" to 7, "max_temp" to 35)
    private val climate = EntityState("climate.den", "heat", limits + mapOf("supported_features" to 1, "temperature" to 21))

    private inner class Dialog(version: String = "2026.12.0", component: String = "logbook") {
        val store = EntityStore()
        val config = JSONObject().put("version", version).put("components", JSONArray().put(component))
        private val session = testSession(store, haConfig = { config })
        val sheet = MoreInfoSheet(testContext(activity, session = session)) {}
        val body = ((sheet.surface as ViewGroup).getChildAt(1) as ScrollView).getChildAt(0) as MoreInfoBody
        var builds = 0

        init {
            // Each body gets one members section, even for an entity without members.
            body.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) {
                    if (child is MoreInfoMembersView) builds++
                }

                override fun onChildViewRemoved(parent: View, child: View) = Unit
            })
        }

        fun draw(): Bitmap {
            main.idle()
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            sheet.measure(exact(720), exact(1100))
            sheet.layout(0, 0, 720, 1100)
            assertFalse(sheet.isDismissed)
            val panel = sheet.surface
            return Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888).also { panel.draw(Canvas(it)) }
        }
    }

    private fun checkFirstState(state: EntityState, beforeFrame: Boolean = false, version: String = "2026.12.0", builds: Int = 1) {
        val late = Dialog(version)
        assertNull("fixture must open natively", MoreInfoRoute.handOff(state.entityId, state, late.store, haConfig = { late.config }))
        late.sheet.show(state.entityId)
        if (!beforeFrame) late.draw().recycle()
        late.store.putLocal(state)
        val actual = late.draw()
        val fresh = Dialog(version)
        fresh.store.putLocal(state)
        fresh.sheet.show(state.entityId)
        val expected = fresh.draw()
        assertEquals("body builds for ${state.entityId}", builds, late.builds)
        assertTrue("late and fresh ${state.entityId} must draw alike", expected.sameAs(actual))
        late.store.putLocal(state.copy(attributes = state.attributes + ("friendly_name" to "Updated")))
        main.idle()
        assertEquals("ordinary update after first state", builds, late.builds)
        actual.recycle()
        expected.recycle()
        late.sheet.dismiss()
        fresh.sheet.dismiss()
    }

    @Test fun climateBeforeFirstFrame() = checkFirstState(climate, beforeFrame = true)
    @Test fun climateAfterFirstFrame() = checkFirstState(climate)
    @Test fun humidifier() = checkFirstState(EntityState("humidifier.den", "on", mapOf(
        "humidity" to 45, "current_humidity" to 52, "supported_features" to 1, "mode" to "eco", "available_modes" to listOf("eco", "normal"),
    )))
    @Test fun waterHeater() = checkFirstState(EntityState("water_heater.tank", "eco", mapOf(
        "min_temp" to 35, "max_temp" to 65,
        "supported_features" to 15, "temperature" to 50, "current_temperature" to 48, "operation_list" to listOf("off", "eco", "gas"),
    )))
    @Test fun climateRange() = checkFirstState(EntityState("climate.den", "heat_cool", limits + mapOf(
        "supported_features" to 2, "target_temp_low" to 19, "target_temp_high" to 25,
    )))
    @Test fun unavailableClimate() = checkFirstState(EntityState("climate.den", "unavailable", limits))
    @Test fun unavailableLight() = checkFirstState(EntityState("light.desk", "unavailable", mapOf("supported_color_modes" to listOf("rgb"))))
    @Test fun unavailableFan() = checkFirstState(EntityState("fan.den", "unavailable", mapOf("supported_features" to 1)))
    @Test fun unavailablePlayer() = checkFirstState(EntityState("media_player.den", "unavailable", mapOf("supported_features" to 152463)))
    @Test fun unavailableCover() = checkFirstState(EntityState("cover.den", "unavailable", mapOf("supported_features" to 15)))
    @Test fun switchOnlyLight() = checkFirstState(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("onoff"))))
    @Test fun colorLight() = checkFirstState(EntityState("light.desk", "on", mapOf(
        "brightness" to 125, "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb", "rgb_color" to listOf(255, 120, 0),
    )))
    @Test fun fan() = checkFirstState(EntityState("fan.den", "on", mapOf("supported_features" to 1, "percentage" to 50)))
    @Test fun mediaPlayer() = checkFirstState(EntityState("media_player.den", "playing", mapOf(
        "supported_features" to 152463, "volume_level" to 0.5, "media_title" to "News",
    )))
    private val cover = EntityState("cover.den", "open", mapOf("supported_features" to 15, "current_position" to 60))
    @Test fun coverWithPosition() = checkFirstState(cover)
    @Test fun legacyCoverNeedsItsFeaturesAtMount() = checkFirstState(cover, version = "2026.11.0", builds = 2)

    @Test fun changingFeaturesAfterTheFirstStateStillRebuilds() {
        val dialog = Dialog()
        dialog.sheet.show(cover.entityId)
        dialog.store.putLocal(cover.copy(attributes = mapOf("supported_features" to 3)))
        main.idle()
        assertEquals(1, dialog.builds)
        dialog.store.putLocal(cover)
        main.idle()
        assertEquals(2, dialog.builds)
        dialog.sheet.dismiss()
    }

    @Test fun firstUnavailableStateThenNewFeaturesBuildsTheAvailableControlsOnce() {
        val dialog = Dialog()
        dialog.sheet.show(cover.entityId)
        assertEquals(View.GONE, dialog.sheet.historyTabButton.visibility)
        dialog.store.putLocal(cover.copy(state = "unavailable", attributes = mapOf("supported_features" to 3)))
        main.idle()
        assertEquals(1, dialog.builds)
        assertEquals(View.VISIBLE, dialog.sheet.historyTabButton.visibility)
        dialog.store.putLocal(cover)
        main.idle()
        assertEquals(2, dialog.builds)
        dialog.store.putLocal(cover.copy(state = "closing"))
        main.idle()
        assertEquals(2, dialog.builds)
        dialog.sheet.dismiss()
    }

    @Test fun defaultDialogBuildsAgainForActivityOnItsFirstState() {
        val dialog = Dialog()
        val state = EntityState("binary_sensor.door", "off", emptyMap())
        fun activityCount() = (0 until dialog.body.childCount).count { dialog.body.getChildAt(it) is MoreInfoLogbookView }
        dialog.sheet.show(state.entityId)
        assertEquals(0, activityCount())
        dialog.store.putLocal(state)
        main.idle()
        assertEquals(2, dialog.builds)
        assertEquals(1, activityCount())
        dialog.sheet.dismiss()
    }

    @Test fun firstStateDuringHistory() = checkReturnToControls(details = false)
    @Test fun firstStateDuringDetails() = checkReturnToControls(details = true)

    private fun checkReturnToControls(details: Boolean) {
        val dialog = Dialog(component = "history")
        val sheet = dialog.sheet
        sheet.show(climate.entityId, details = details)
        if (!details) {
            assertEquals(View.VISIBLE, sheet.historyTabButton.visibility)
            sheet.historyTabButton.performClick()
            assertTrue(sheet.isShowingHistory)
        }
        dialog.store.putLocal(climate)
        main.idle()
        val beforeBack = dialog.builds
        sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        main.idle()
        assertEquals("Back builds the controls", beforeBack + 1, dialog.builds)
        dialog.store.putLocal(climate.copy(attributes = climate.attributes + ("temperature" to 22)))
        main.idle()
        assertEquals("a new target keeps those controls", beforeBack + 1, dialog.builds)
        sheet.dismiss()
    }

    @Test fun missingStateKeepsTheDialHiddenAndCloseIgnoresALateAnswer() {
        val dialog = Dialog()
        dialog.sheet.show(climate.entityId)
        main.idleFor(Duration.ofSeconds(31))
        assertEquals(View.GONE, dialog.body.getChildAt(0).visibility)
        dialog.sheet.dismiss()
        dialog.store.putLocal(climate)
        main.idle()
        assertEquals(View.GONE, dialog.body.getChildAt(0).visibility)
        assertEquals(1, dialog.builds)
    }

    @Test fun firstStateCanStillSendTheDialogToHomeAssistant() {
        val dialog = Dialog()
        val handoffs = mutableListOf<String>()
        dialog.sheet.inFrontend = { id, _, _ -> handoffs += id }
        dialog.sheet.show(climate.entityId)
        dialog.store.putLocal(climate.copy(attributes = mapOf("custom_ui_more_info" to "custom-dialog")))
        main.idle()
        assertEquals(listOf(climate.entityId), handoffs)
        assertEquals(View.GONE, dialog.body.getChildAt(0).visibility)
        dialog.sheet.dismiss()
    }
}
